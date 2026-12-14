using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Extensions.Hosting;
using Zaprett.Core.Platform;

namespace Zaprett.Service.Update;

/// <summary>When the background check is due: update.check of config.json on (default true), and the last check
/// (successful or not) at least a day ago. The first check waits a few minutes after the service start (the network
/// and the engine come up first). Pure, for the tests.</summary>
public static class UpdateCheckPlan
{
    public static readonly TimeSpan Interval = TimeSpan.FromHours(24);
    public static readonly TimeSpan FirstDelay = TimeSpan.FromMinutes(3);

    public static (bool Check, string Channel) Settings(JsonObject? config)
    {
        var u = config?["update"] as JsonObject;
        bool check = u?["check"] is JsonValue c && c.TryGetValue<bool>(out var b) ? b : true;
        string channel = u?["channel"] is JsonValue ch && ch.TryGetValue<string>(out var s) && s is "stable" or "beta" ? s : "stable";
        return (check, channel);
    }

    public static bool Due(DateTimeOffset now, DateTimeOffset? lastAttempt) => lastAttempt is null || now - lastAttempt >= Interval;
}

/// <summary>
/// Follows an installation started by the previous version to its end (<see cref="UpdateControl.FinishPendingAsync"/>),
/// then checks for a new version once a day when update.check is on. It only notifies: the result is shown by "status"
/// (update.available), from which the tray tells the user; nothing is installed without an explicit update.install.
/// </summary>
public sealed class UpdateCheckService(UpdateControl control, PlatformServices platform, Zaprett.Service.Hosting.StartupGate gate) : BackgroundService
{
    private static readonly TimeSpan Tick = TimeSpan.FromMinutes(10);

    private string AttemptFile => Path.Combine(platform.Paths.RunDir, "update-check-attempt.json");

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        try
        {
            await control.FinishPendingAsync(platform.Clock, stoppingToken).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
            return;
        }
        catch (Exception e)
        {
            platform.Log.Error($"update: following the last installation failed: {e.Message}");
        }
        try
        {
            await gate.Done.WaitAsync(TimeSpan.FromMinutes(10), stoppingToken).ConfigureAwait(false);
        }
        catch (TimeoutException)
        {
        }
        catch (OperationCanceledException)
        {
            return;
        }
        try
        {
            await platform.Clock.Delay(UpdateCheckPlan.FirstDelay, stoppingToken).ConfigureAwait(false);
            while (!stoppingToken.IsCancellationRequested)
            {
                var (check, channel) = UpdateCheckPlan.Settings(ReadConfig());
                var now = platform.Clock.Now;
                if (check && UpdateCheckPlan.Due(now, LastAttempt()))
                {
                    SaveAttempt(now);
                    try
                    {
                        var r = await control.CheckAsync(channel, stoppingToken).ConfigureAwait(false);
                        platform.Log.Info($"update: daily check ({channel}): {r["message"]?.GetValue<string>() ?? r.ToJsonString()}");
                    }
                    catch (Exception e) when (e is not OperationCanceledException)
                    {
                        platform.Log.Warn($"update: daily check failed: {e.Message}");
                    }
                }
                await platform.Clock.Delay(Tick, stoppingToken).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException)
        {
        }
    }

    private DateTimeOffset? LastAttempt()
    {
        try
        {
            if (File.Exists(AttemptFile) && JsonNode.Parse(File.ReadAllText(AttemptFile))?["at"] is JsonValue v && v.TryGetValue<long>(out var at))
                return DateTimeOffset.FromUnixTimeSeconds(at);
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException)
        {
        }
        return null;
    }

    private void SaveAttempt(DateTimeOffset now)
    {
        try
        {
            Directory.CreateDirectory(platform.Paths.RunDir);
            File.WriteAllText(AttemptFile, "{\"at\":" + now.ToUnixTimeSeconds().ToString(CultureInfo.InvariantCulture) + "}");
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            platform.Log.Warn($"update: {AttemptFile}: {e.Message}");
        }
    }

    private JsonObject? ReadConfig()
    {
        try
        {
            return File.Exists(platform.Paths.ConfigFile) ? JsonNode.Parse(File.ReadAllText(platform.Paths.ConfigFile)) as JsonObject : null;
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
