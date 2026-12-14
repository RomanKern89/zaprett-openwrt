using System.Globalization;
using System.Security.AccessControl;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Microsoft.Win32;
using Zaprett.Core.Platform;
using Zaprett.Core.Text;
using Zaprett.UpdateVerify;

namespace Zaprett.Service.Update;

/// <summary>Where and how <see cref="UpdateControl"/> works; everything a test needs to replace.</summary>
public sealed class UpdateOptions
{
    /// <summary>Published locations of the manifest (docs/BUILD-WIN.md, "Program update"): the manifest of a channel
    /// is &lt;base&gt;/windows/&lt;channel&gt;/update.json with update.json.sig next to it. GitHub Pages first, the raw
    /// file of the gh-pages branch second (github.io is blocked by some providers in Russia).</summary>
    public static readonly IReadOnlyList<string> PublishedBases =
    [
        "https://romankern89.github.io/zaprett-openwrt",
        "https://raw.githubusercontent.com/RomanKern89/zaprett-openwrt/gh-pages",
    ];

    /// <summary>HKLM\SOFTWARE\zaprett value (REG_SZ) of the administrator's test override of the manifest location:
    /// only this base is used, and http:// is allowed in it and in the manifest. The signature is checked as always.</summary>
    public const string OverrideValueName = "UpdateManifestBase";

    public required string CurrentVersion { get; init; }

    /// <summary>%CommonProgramFiles%\zaprett\Installer: the package cache of zaprett-setup.exe, the source a repair takes
    /// its files from. Only SYSTEM and administrators can write there.</summary>
    public required string CacheRoot { get; init; }

    public required string RunDir { get; init; }
    public required string LogDir { get; init; }
    public byte[] PublicKey { get; init; } = UpdateKeys.ProductionPublicKey;
    public IReadOnlyList<string> Bases { get; init; } = PublishedBases;
    public Func<string?> OverrideBase { get; init; } = ReadOverrideFromRegistry;
    public Func<DateTimeOffset> Now { get; init; } = () => DateTimeOffset.UtcNow;
    public TimeSpan ManifestTimeout { get; init; } = TimeSpan.FromSeconds(20);

    /// <summary>A new version folder in the cache gets its own protected ACL (SYSTEM and administrators write, users
    /// read). Off in tests, which do not run as SYSTEM.</summary>
    public bool ProtectCacheFolder { get; init; } = true;

    /// <summary>How long a started installation counts as running (a second install is refused meanwhile); also the
    /// longest wait of the new service for the installer's result.</summary>
    public TimeSpan InstallWindow { get; init; } = TimeSpan.FromMinutes(60);

    /// <summary>Pause between two looks at the installer log while waiting for its result.</summary>
    public TimeSpan PollInterval { get; init; } = TimeSpan.FromSeconds(5);

    public static string? ReadOverrideFromRegistry()
    {
        using var hklm = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64);
        using var key = hklm.OpenSubKey(@"SOFTWARE\zaprett");
        return key?.GetValue(OverrideValueName) is string s && s.Trim().Length > 0 ? s.Trim() : null;
    }
}

/// <summary>
/// Program updates of the service (ARCHITECTURE-WIN W-7): update.check fetches the signed manifest of the channel,
/// verifies the ed25519 signature over its exact bytes with the key built into the program BEFORE parsing it, and
/// compares the version with the installed one (no downgrades). update.install downloads the MSI into the package
/// cache of zaprett-setup.exe (%CommonProgramFiles%\zaprett\Installer\&lt;version&gt;, so that "Repair" keeps working),
/// checks its size and SHA-256 against the signed manifest and starts it quietly through a one-shot scheduled task
/// (<see cref="ScheduledTaskLauncher"/>): the MSI stops this service, replaces it and starts the new one, which
/// brings the tray back and records the result (<see cref="FinishPendingAsync"/>). User settings live in
/// C:\ProgramData\zaprett and HKLM\SOFTWARE\zaprett, which a major upgrade keeps.
/// </summary>
public sealed partial class UpdateControl(UpdateOptions o, IUpdateHttp http, IUpdateLauncher launcher, ILog log) : IUpdateControl, IDisposable
{
    public const string StateFileName = "update-state.json";
    public const string CheckFileName = "update-check.json";
    private const int MaxSignatureBytes = 512;

    private readonly SemaphoreSlim _installGate = new(1, 1);
    private readonly Lock _gate = new();
    private JsonObject? _lastCheck;
    private bool _lastCheckLoaded;

    private string StatePath => Path.Combine(o.RunDir, StateFileName);
    private string CheckPath => Path.Combine(o.RunDir, CheckFileName);

    private sealed record Fetched(UpdateManifest Manifest, Uri Source, bool Override);

    public void Dispose() => _installGate.Dispose();

    /* ---------- check ---------- */

    public async Task<JsonObject> CheckAsync(string channel, CancellationToken ct)
    {
        var (fetched, fail) = await FetchAsync(channel, ct).ConfigureAwait(false);
        if (fetched == null)
            return fail!;
        return Describe(fetched, channel, remember: true);
    }

    private JsonObject Describe(Fetched f, string channel, bool remember)
    {
        var current = UpdateVersion.Parse(o.CurrentVersion);
        var latest = UpdateVersion.Parse(f.Manifest.Version);
        int cmp = latest.CompareTo(current);
        var r = new JsonObject
        {
            ["ok"] = true,
            ["channel"] = channel,
            ["current"] = current.ToString(),
            ["latest"] = latest.ToString(),
            ["available"] = cmp > 0,
            // the field name of the interface since 0.1.0 (SettingsViewModel)
            ["update_available"] = cmp > 0,
            ["newer_installed"] = cmp < 0,
            ["notes_url"] = f.Manifest.NotesUrl?.AbsoluteUri,
            ["size"] = f.Manifest.Size,
            ["released_at"] = f.Manifest.ReleasedAt.ToUnixTimeSeconds(),
            ["source"] = f.Source.AbsoluteUri,
            ["override"] = f.Override ? true : null,
            ["message"] = cmp > 0 ? T.S("upd.available", latest.ToString(), current.ToString())
                : cmp == 0 ? T.S("upd.up_to_date", current.ToString())
                : T.S("upd.newer_installed", latest.ToString(), current.ToString()),
        };
        if (remember)
        {
            var saved = new JsonObject
            {
                ["checked_at"] = o.Now().ToUnixTimeSeconds(), ["channel"] = channel, ["current"] = current.ToString(),
                ["latest"] = latest.ToString(), ["available"] = cmp > 0, ["notes_url"] = f.Manifest.NotesUrl?.AbsoluteUri,
            };
            lock (_gate)
            {
                _lastCheck = saved;
                _lastCheckLoaded = true;
            }
            TryWriteJson(CheckPath, saved);
        }
        return r;
    }

    /// <summary>The first location that gives a manifest with a valid signature for this channel; the reasons of every
    /// failed location otherwise.</summary>
    private async Task<(Fetched? Ok, JsonObject? Fail)> FetchAsync(string channel, CancellationToken ct)
    {
        IReadOnlyList<string> bases = o.Bases;
        bool overridden = false;
        var ov = o.OverrideBase();
        if (ov != null)
        {
            if (!Uri.TryCreate(ov, UriKind.Absolute, out var ou) || (ou.Scheme != Uri.UriSchemeHttps && ou.Scheme != Uri.UriSchemeHttp)
                || ou.UserInfo.Length > 0 || ou.Query.Length > 0 || ou.Fragment.Length > 0)
                return (null, Fail("bad_value", T.S("upd.check_failed", $"HKLM\\SOFTWARE\\zaprett {UpdateOptions.OverrideValueName} '{ov}' is not an http(s) URL")));
            bases = [ov];
            overridden = true;
            log.Warn($"update: manifest location overridden by HKLM\\SOFTWARE\\zaprett {UpdateOptions.OverrideValueName}: {ov}");
        }
        var reasons = new List<string>();
        foreach (var b in bases)
        {
            var manifestUrl = new Uri($"{b.TrimEnd('/')}/windows/{channel}/update.json");
            var sigUrl = new Uri(manifestUrl.AbsoluteUri + ".sig");
            byte[] manifest, sig;
            try
            {
                manifest = await http.GetBytesAsync(manifestUrl, UpdateVerifier.MaxManifestBytes, o.ManifestTimeout, ct).ConfigureAwait(false);
                sig = await http.GetBytesAsync(sigUrl, MaxSignatureBytes, o.ManifestTimeout, ct).ConfigureAwait(false);
            }
            catch (UpdateHttpException e)
            {
                reasons.Add(e.Message);
                log.Warn($"update: {e.Message}");
                continue;
            }
            // ASCII only: anything else in the signature file makes it invalid base64
            var sigText = Encoding.ASCII.GetString(sig.Select(x => x < 128 ? x : (byte)'?').ToArray());
            var v = UpdateVerifier.Verify(manifest, sigText, o.PublicKey, allowHttp: overridden);
            if (!v.IsValid)
            {
                var why = $"{manifestUrl}: {v.Status}: {v.Error}";
                reasons.Add(why);
                log.Warn($"update: refused {why}");
                continue;
            }
            if (v.Manifest!.Channel != channel)
            {
                var why = $"{manifestUrl}: the manifest is for the channel '{v.Manifest.Channel}'";
                reasons.Add(why);
                log.Warn($"update: refused {why}");
                continue;
            }
            return (new Fetched(v.Manifest, manifestUrl, overridden), null);
        }
        return (null, Fail("update_check_failed", T.S("upd.check_failed", string.Join("; ", reasons)),
            new JsonObject { ["reasons"] = new JsonArray(reasons.Select(x => (JsonNode?)x).ToArray()) }));
    }

    /* ---------- install ---------- */

    public Task<JsonObject> InstallAsync(string channel, CancellationToken ct) => InstallAsync(channel, (_, _) => { }, ct);

    public async Task<JsonObject> InstallAsync(string channel, Action<int, string?> progress, CancellationToken ct)
    {
        if (!await _installGate.WaitAsync(0, ct).ConfigureAwait(false))
            return Fail("update_busy", T.S("upd.busy"));
        try
        {
            var st = ReadJson(StatePath);
            if (st?["state"]?.GetValue<string>() == "installing" && Long(st["started_at"]) is { } started
                && o.Now() - DateTimeOffset.FromUnixTimeSeconds(started) < o.InstallWindow)
                return Fail("update_busy", T.S("upd.busy"));

            var (f, fail) = await FetchAsync(channel, ct).ConfigureAwait(false);
            if (f == null)
                return fail!;
            var check = Describe(f, channel, remember: true);
            if (check["available"]?.GetValue<bool>() != true)
                return Fail("up_to_date", check["message"]!.GetValue<string>());
            var m = f.Manifest;
            var version = UpdateVersion.Parse(m.Version);
            var dir = Path.Combine(o.CacheRoot, version.Numbers);
            var name = MsiNameRegex().IsMatch(Path.GetFileName(m.MsiUrl.AbsolutePath)) ? Path.GetFileName(m.MsiUrl.AbsolutePath)
                : $"zaprett-{version.Numbers}-x64.msi";
            var msi = Path.Combine(dir, name);
            bool createdDir;
            try
            {
                createdDir = EnsureCacheFolder(dir);
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                return Fail("write_failed", T.S("upd.cache_failed", e.Message));
            }

            if (!(File.Exists(msi) && FileMatches(msi, m)))
            {
                var part = msi + ".part";
                progress(5, T.S("upd.downloading", version.ToString()));
                try
                {
                    await using (var fs = new FileStream(part, FileMode.Create, FileAccess.Write, FileShare.None))
                    {
                        int lastPct = -1;
                        await http.DownloadAsync(m.MsiUrl, fs, m.Size, n =>
                        {
                            int pct = 5 + (int)(80 * Math.Min(n, m.Size) / m.Size);
                            if (pct != lastPct)
                            {
                                lastPct = pct;
                                progress(pct, T.S("upd.downloading", version.ToString()));
                            }
                        }, ct).ConfigureAwait(false);
                        await fs.FlushAsync(ct).ConfigureAwait(false);
                    }
                    progress(88, T.S("upd.verifying"));
                    if (!FileMatches(part, m))
                    {
                        Discard(part, dir, createdDir);
                        log.Warn($"update: {m.MsiUrl} does not match the signed manifest (size {m.Size}, sha256 {m.Sha256}): deleted");
                        return Fail("bad_package", T.S("upd.bad_package"));
                    }
                    File.Move(part, msi, overwrite: true);
                }
                catch (UpdateHttpException e)
                {
                    Discard(part, dir, createdDir);
                    log.Warn($"update: download failed: {e.Message}");
                    return Fail("download_failed", T.S("upd.download_failed", e.Message));
                }
                catch (OperationCanceledException)
                {
                    Discard(part, dir, createdDir);
                    return Fail("cancelled", T.S("call.cancelled"));
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException)
                {
                    Discard(part, dir, createdDir);
                    return Fail("write_failed", T.S("upd.cache_failed", e.Message));
                }
            }

            // the cache folder is writable only by SYSTEM and administrators; still the file is checked once more right
            // before msiexec gets it
            progress(92, T.S("upd.verifying"));
            if (!FileMatches(msi, m))
            {
                Discard(msi, dir, createdDir);
                return Fail("bad_package", T.S("upd.bad_package"));
            }
            Directory.CreateDirectory(o.LogDir);
            var now = o.Now();
            var logPath = Path.Combine(o.LogDir, $"update-{version}-{now.UtcDateTime.ToString("yyyyMMdd-HHmmss", CultureInfo.InvariantCulture)}.log");
            var current = UpdateVersion.Parse(o.CurrentVersion).ToString();
            var state = new JsonObject
            {
                ["version"] = 1, ["state"] = "installing", ["from"] = current, ["to"] = version.ToString(), ["msi"] = msi,
                ["log"] = logPath, ["started_at"] = now.ToUnixTimeSeconds(),
            };
            try
            {
                WriteJson(StatePath, state);
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                return Fail("write_failed", T.S("upd.cache_failed", e.Message));
            }
            progress(96, T.S("upd.starting"));
            try
            {
                launcher.Launch(msi, logPath);
            }
            catch (Exception e) when (e is InvalidOperationException or IOException or UnauthorizedAccessException
                                          or System.ComponentModel.Win32Exception or ArgumentException)
            {
                state["state"] = "failed";
                state["message"] = e.Message;
                state["finished_at"] = o.Now().ToUnixTimeSeconds();
                TryWriteJson(StatePath, state);
                log.Error($"update: could not start the installer: {e.Message}");
                return Fail("launch_failed", T.S("upd.launch_failed", e.Message));
            }
            log.Info($"update: installing {current} -> {version} from {msi} (manifest {f.Source}), log {logPath}");
            progress(100, T.S("upd.started", version.ToString(), logPath));
            return new JsonObject
            {
                ["ok"] = true, ["started"] = true, ["from"] = current, ["version"] = version.ToString(), ["msi"] = msi, ["log"] = logPath,
                ["message"] = T.S("upd.started", version.ToString(), logPath),
            };
        }
        finally
        {
            _installGate.Release();
        }
    }

    [GeneratedRegex(@"^[A-Za-z0-9][A-Za-z0-9._-]{0,99}\.msi$", RegexOptions.CultureInvariant | RegexOptions.IgnoreCase)]
    private static partial Regex MsiNameRegex();

    /// <summary>Creates the version folder of the cache (true when it did not exist). A new folder gets a protected ACL:
    /// SYSTEM and administrators full control, users read.</summary>
    private bool EnsureCacheFolder(string dir)
    {
        if (Directory.Exists(dir))
            return false;
        Directory.CreateDirectory(dir);
        if (o.ProtectCacheFolder && OperatingSystem.IsWindows())
        {
            var ds = new DirectorySecurity();
            ds.SetSecurityDescriptorSddlForm("D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)");
            new DirectoryInfo(dir).SetAccessControl(ds);
        }
        return true;
    }

    private static bool FileMatches(string path, UpdateManifest m)
    {
        try
        {
            using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read);
            return UpdateVerifier.MatchesFile(m, fs);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    private static void Discard(string file, string dir, bool createdDir)
    {
        try
        {
            File.Delete(file);
            if (createdDir && Directory.Exists(dir) && !Directory.EnumerateFileSystemEntries(dir).Any())
                Directory.Delete(dir);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
    }

    /* ---------- after the installer ---------- */

    /// <summary>
    /// At every service start: an installation recorded as "installing" is followed until msiexec has written its result
    /// into the verbose log ("MainEngineThread is returning N"), then the result is recorded, the scheduled task is
    /// deleted and, after a successful update, the package cache keeps only the installed version (as zaprett-setup.exe
    /// does). The new version usually starts while msiexec still removes the old one, so this waits.
    /// </summary>
    public async Task FinishPendingAsync(IClock clock, CancellationToken ct)
    {
        var st = ReadJson(StatePath);
        if (st?["state"]?.GetValue<string>() != "installing")
            return;
        var to = st["to"]?.GetValue<string>();
        var logPath = st["log"]?.GetValue<string>();
        var startedAt = Long(st["started_at"]) is { } s ? DateTimeOffset.FromUnixTimeSeconds(s) : o.Now();
        int? code = null;
        while (!ct.IsCancellationRequested)
        {
            code = logPath == null ? null : InstallerResult(logPath);
            if (code != null || o.Now() - startedAt >= o.InstallWindow)
                break;
            // no log at all long after the start: the task did not run msiexec
            if (logPath != null && !File.Exists(logPath) && o.Now() - startedAt >= TimeSpan.FromMinutes(5))
                break;
            await clock.Delay(o.PollInterval, ct).ConfigureAwait(false);
        }
        if (ct.IsCancellationRequested)
            return;
        // msiexec writes the result line shortly before it exits; the task instance ends with it
        if (code != null)
            await clock.Delay(TimeSpan.FromSeconds(10), ct).ConfigureAwait(false);
        bool installedTarget = to != null && UpdateVersion.TryParse(to, out var target) && UpdateVersion.TryParse(o.CurrentVersion, out var cur)
            && target.Numbers == cur.Numbers;
        bool success = installedTarget && code is null or 0 or 3010 or 1641;
        st["state"] = success ? "done" : "failed";
        st["code"] = code;
        st["finished_at"] = o.Now().ToUnixTimeSeconds();
        if (!success)
            st["message"] = code == null ? "the installer gave no result" : $"msiexec exit code {code}";
        TryWriteJson(StatePath, st);
        launcher.Cleanup();
        if (success)
        {
            PruneCache(UpdateVersion.Parse(o.CurrentVersion).Numbers);
            log.Info($"update: {st["from"]} -> {to} installed (msiexec {code?.ToString(CultureInfo.InvariantCulture) ?? "?"}), log {logPath}");
        }
        else
            log.Error($"update: installing {to} failed: {st["message"]} (installed version {o.CurrentVersion}), log {logPath}");
    }

    /// <summary>The exit code msiexec reports in its verbose log, null while it is still running (or no log).</summary>
    public static int? InstallerResult(string logPath)
    {
        string text;
        try
        {
            using var fs = new FileStream(logPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            var bytes = new byte[fs.Length];
            fs.ReadExactly(bytes);
            text = bytes.Length >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE ? Encoding.Unicode.GetString(bytes, 2, bytes.Length - 2)
                : Encoding.Latin1.GetString(bytes);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return null;
        }
        var matches = ResultRegex().Matches(text);
        return matches.Count == 0 ? null : int.Parse(matches[^1].Groups[1].Value, CultureInfo.InvariantCulture);
    }

    [GeneratedRegex(@"MainEngineThread is returning (\d+)", RegexOptions.CultureInvariant)]
    private static partial Regex ResultRegex();

    private void PruneCache(string keep)
    {
        try
        {
            if (!Directory.Exists(o.CacheRoot))
                return;
            foreach (var sub in Directory.GetDirectories(o.CacheRoot))
                if (!string.Equals(Path.GetFileName(sub), keep, StringComparison.OrdinalIgnoreCase))
                {
                    Directory.Delete(sub, true);
                    log.Info($"update: removed the old package {sub}");
                }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            log.Warn($"update: package cache: {e.Message}");
        }
    }

    /* ---------- status ---------- */

    /// <summary>The last check ({current, latest, available, checked_at}) and the last installation.</summary>
    public JsonObject? Notice
    {
        get
        {
            JsonObject? check;
            lock (_gate)
            {
                if (!_lastCheckLoaded)
                {
                    _lastCheck = ReadJson(CheckPath);
                    _lastCheckLoaded = true;
                }
                check = _lastCheck;
            }
            var st = ReadJson(StatePath);
            if (check == null && st == null)
                return null;
            var r = new JsonObject { ["current"] = UpdateVersion.TryParse(o.CurrentVersion, out var cur) ? cur.ToString() : o.CurrentVersion };
            if (check != null)
            {
                // a check made by the previous version says nothing about this one
                var latest = check["latest"]?.GetValue<string>();
                bool available = latest != null && UpdateVersion.TryParse(latest, out var lv) && lv > cur;
                r["latest"] = latest;
                r["available"] = available;
                r["checked_at"] = check["checked_at"]?.DeepClone();
                r["notes_url"] = check["notes_url"]?.DeepClone();
            }
            if (st != null)
                r["install"] = new JsonObject
                {
                    ["state"] = st["state"]?.DeepClone(), ["from"] = st["from"]?.DeepClone(), ["version"] = st["to"]?.DeepClone(),
                    ["code"] = st["code"]?.DeepClone(), ["log"] = st["log"]?.DeepClone(), ["message"] = st["message"]?.DeepClone(),
                    ["finished_at"] = st["finished_at"]?.DeepClone(),
                };
            return r;
        }
    }

    /* ---------- helpers ---------- */

    private static JsonObject Fail(string error, string message, JsonObject? extra = null)
    {
        var r = new JsonObject { ["ok"] = false, ["error"] = error, ["message"] = message };
        if (extra != null)
            foreach (var (k, v) in extra.ToList())
            {
                extra.Remove(k);
                r[k] = v;
            }
        return r;
    }

    private static long? Long(JsonNode? n) => n is JsonValue v && v.TryGetValue<long>(out var l) ? l : null;

    private static JsonObject? ReadJson(string path)
    {
        try
        {
            return File.Exists(path) ? JsonNode.Parse(File.ReadAllText(path)) as JsonObject : null;
        }
        catch (Exception e) when (e is IOException or JsonException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    private static void WriteJson(string path, JsonObject obj)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var tmp = path + ".tmp";
        File.WriteAllText(tmp, obj.ToJsonString(new JsonSerializerOptions { WriteIndented = true }), new UTF8Encoding(false));
        File.Move(tmp, path, overwrite: true);
    }

    private void TryWriteJson(string path, JsonObject obj)
    {
        try
        {
            WriteJson(path, obj);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            log.Warn($"update: could not write {path}: {e.Message}");
        }
    }
}
