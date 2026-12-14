using System.Net;
using System.Net.Http.Headers;

namespace Zaprett.Service.Update;

/// <summary>Downloads of the update: the small signed manifest and the MSI (streamed into a file with a size cap).</summary>
public interface IUpdateHttp
{
    /// <summary>The whole body, at most <paramref name="maxBytes"/>; throws <see cref="UpdateHttpException"/> on any failure.</summary>
    Task<byte[]> GetBytesAsync(Uri url, int maxBytes, TimeSpan timeout, CancellationToken ct);

    /// <summary>Streams the body into <paramref name="target"/>; stops with <see cref="UpdateHttpException"/> as soon as it
    /// is longer than <paramref name="maxBytes"/>. <paramref name="progress"/> gets the bytes written so far.</summary>
    Task DownloadAsync(Uri url, Stream target, long maxBytes, Action<long>? progress, CancellationToken ct);
}

public sealed class UpdateHttpException(string message, Exception? inner = null) : Exception(message, inner);

/// <summary><see cref="IUpdateHttp"/> over HttpClient (system proxy settings of the service account, redirects followed:
/// GitHub release assets redirect to their storage host).</summary>
public sealed class UpdateHttp : IUpdateHttp, IDisposable
{
    /// <summary>No data for this long while the MSI downloads: the download is given up.</summary>
    public static readonly TimeSpan StallTimeout = TimeSpan.FromSeconds(60);

    private readonly HttpClient _client;

    public UpdateHttp(string version, HttpMessageHandler? handler = null)
    {
        _client = new HttpClient(handler ?? new SocketsHttpHandler
        {
            AllowAutoRedirect = true,
            MaxAutomaticRedirections = 5,
            AutomaticDecompression = DecompressionMethods.None,
            PooledConnectionLifetime = TimeSpan.FromMinutes(2),
            ConnectTimeout = TimeSpan.FromSeconds(15),
        })
        { Timeout = Timeout.InfiniteTimeSpan };
        _client.DefaultRequestHeaders.UserAgent.Add(new ProductInfoHeaderValue("zaprett-windows", version));
    }

    public async Task<byte[]> GetBytesAsync(Uri url, int maxBytes, TimeSpan timeout, CancellationToken ct)
    {
        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(timeout);
        try
        {
            using var resp = await SendAsync(url, cts.Token).ConfigureAwait(false);
            if (resp.Content.Headers.ContentLength is { } len && len > maxBytes)
                throw new UpdateHttpException($"{url}: {len} bytes, more than {maxBytes}");
            await using var body = await resp.Content.ReadAsStreamAsync(cts.Token).ConfigureAwait(false);
            using var ms = new MemoryStream();
            var buf = new byte[16384];
            int n;
            while ((n = await body.ReadAsync(buf, cts.Token).ConfigureAwait(false)) > 0)
            {
                if (ms.Length + n > maxBytes)
                    throw new UpdateHttpException($"{url}: more than {maxBytes} bytes");
                ms.Write(buf, 0, n);
            }
            return ms.ToArray();
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            throw new UpdateHttpException($"{url}: no answer in {timeout.TotalSeconds:0} s");
        }
        catch (HttpRequestException e)
        {
            throw new UpdateHttpException($"{url}: {e.Message}", e);
        }
    }

    public async Task DownloadAsync(Uri url, Stream target, long maxBytes, Action<long>? progress, CancellationToken ct)
    {
        using var stall = CancellationTokenSource.CreateLinkedTokenSource(ct);
        stall.CancelAfter(StallTimeout);
        try
        {
            using var resp = await SendAsync(url, stall.Token).ConfigureAwait(false);
            if (resp.Content.Headers.ContentLength is { } len && len > maxBytes)
                throw new UpdateHttpException($"{url}: {len} bytes, the signed size is {maxBytes}");
            await using var body = await resp.Content.ReadAsStreamAsync(stall.Token).ConfigureAwait(false);
            var buf = new byte[1 << 16];
            long total = 0;
            int n;
            while ((n = await body.ReadAsync(buf, stall.Token).ConfigureAwait(false)) > 0)
            {
                stall.CancelAfter(StallTimeout);
                total += n;
                if (total > maxBytes)
                    throw new UpdateHttpException($"{url}: longer than the signed size {maxBytes}");
                await target.WriteAsync(buf.AsMemory(0, n), ct).ConfigureAwait(false);
                progress?.Invoke(total);
            }
        }
        catch (OperationCanceledException) when (!ct.IsCancellationRequested)
        {
            throw new UpdateHttpException($"{url}: no data for {StallTimeout.TotalSeconds:0} s");
        }
        catch (HttpRequestException e)
        {
            throw new UpdateHttpException($"{url}: {e.Message}", e);
        }
        catch (IOException e) when (e is not FileNotFoundException)
        {
            throw new UpdateHttpException($"{url}: {e.Message}", e);
        }
    }

    private async Task<HttpResponseMessage> SendAsync(Uri url, CancellationToken ct)
    {
        var resp = await _client.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
        if (!resp.IsSuccessStatusCode)
        {
            var code = (int)resp.StatusCode;
            resp.Dispose();
            throw new UpdateHttpException($"{url}: HTTP {code}");
        }
        return resp;
    }

    public void Dispose() => _client.Dispose();
}
