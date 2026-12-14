using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using System.Xml.Linq;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Crypto.Signers;
using Zaprett.Cli;
using Zaprett.Core.Platform;
using Zaprett.Ipc;
using Zaprett.Service.Update;
using Zaprett.UpdateVerify;

namespace Zaprett.Service.Tests;

/// <summary>Program updates of the service (Update/UpdateControl.cs): signature first, versions, mirrors, the test
/// override, the MSI checks against the signed manifest, the hand-over to the installer and its result.</summary>
public sealed class UpdateControlTests : IDisposable
{
    private const string Primary = "https://primary.example/zaprett-openwrt";
    private const string Mirror = "https://mirror.example/gh-pages";

    private readonly TempDir _dir = new();
    private readonly byte[] _seed = RandomNumberGenerator.GetBytes(32);
    private readonly FakeHttp _http = new();
    private readonly FakeLauncher _launcher = new();
    private readonly MemoryLog _log = new();
    private string? _override;
    private DateTimeOffset _now = new(2026, 12, 14, 12, 0, 0, TimeSpan.Zero);

    public void Dispose() => _dir.Dispose();

    private byte[] PublicKey => new Ed25519PrivateKeyParameters(_seed, 0).GeneratePublicKey().GetEncoded();

    private string Sign(byte[] data)
    {
        var s = new Ed25519Signer();
        s.Init(true, new Ed25519PrivateKeyParameters(_seed, 0));
        s.BlockUpdate(data, 0, data.Length);
        return UpdateVerifier.FormatSignature(s.GenerateSignature());
    }

    private string CacheRoot => Path.Combine(_dir.Path, "Installer");
    private string RunDir => Path.Combine(_dir.Path, "run");

    private UpdateControl Make(string current = "0.1.5") => new(new UpdateOptions
    {
        CurrentVersion = current,
        CacheRoot = CacheRoot,
        RunDir = RunDir,
        LogDir = Path.Combine(_dir.Path, "logs"),
        PublicKey = PublicKey,
        Bases = [Primary, Mirror],
        OverrideBase = () => _override,
        Now = () => _now,
        ProtectCacheFolder = false,
        PollInterval = TimeSpan.FromSeconds(5),
    }, _http, _launcher, _log);

    private static byte[] Msi(int size = 3000) => Enumerable.Range(0, size).Select(i => (byte)(i * 7)).ToArray();

    /// <summary>Publishes a signed manifest for the MSI bytes under a base; returns the manifest bytes.</summary>
    private byte[] Publish(string root, string version, byte[] msi, string channel = "stable", string? msiUrl = null,
        long? size = null, string? sha = null, bool sign = true)
    {
        var url = msiUrl ?? $"https://github.example/releases/download/win-v{version}/zaprett-{version}-x64.msi";
        var m = new UpdateManifest(version, channel, new Uri(url), sha ?? Convert.ToHexStringLower(SHA256.HashData(msi)), size ?? msi.Length,
            new DateTimeOffset(2026, 12, 14, 0, 0, 0, TimeSpan.Zero), new Uri("https://github.example/releases/tag/win-v" + version));
        var json = m.ToJsonBytes();
        _http.Files[$"{root}/windows/{channel}/update.json"] = json;
        _http.Files[$"{root}/windows/{channel}/update.json.sig"] = Encoding.ASCII.GetBytes(sign ? Sign(json) : "AAAA\n");
        _http.Files[url] = msi;
        return json;
    }

    private static bool Ok(JsonObject r) => r["ok"]?.GetValue<bool>() == true;
    private static string? Error(JsonObject r) => r["error"]?.GetValue<string>();

    /* ---------- check ---------- */

    [Fact]
    public async Task Check_reports_a_newer_version()
    {
        Publish(Primary, "0.1.6", Msi());
        var r = await Make().CheckAsync("stable", default);
        Assert.True(Ok(r), r.ToJsonString());
        Assert.Equal("0.1.5", r["current"]!.GetValue<string>());
        Assert.Equal("0.1.6", r["latest"]!.GetValue<string>());
        Assert.True(r["available"]!.GetValue<bool>());
        Assert.True(r["update_available"]!.GetValue<bool>());
        Assert.Equal(3000, r["size"]!.GetValue<long>());
        Assert.Equal("https://github.example/releases/tag/win-v0.1.6", r["notes_url"]!.GetValue<string>());
        Assert.Contains("0.1.6", r["message"]!.GetValue<string>());
        Assert.Equal([$"{Primary}/windows/stable/update.json", $"{Primary}/windows/stable/update.json.sig"], _http.Requests);
    }

    [Fact]
    public async Task Same_version_is_not_an_update()
    {
        Publish(Primary, "0.1.5", Msi());
        var c = Make();
        var r = await c.CheckAsync("stable", default);
        Assert.True(Ok(r));
        Assert.False(r["available"]!.GetValue<bool>());
        Assert.False(r["newer_installed"]!.GetValue<bool>());
        var i = await c.InstallAsync("stable", default);
        Assert.Equal("up_to_date", Error(i));
        Assert.Empty(_launcher.Launched);
    }

    [Fact]
    public async Task Downgrade_is_refused()
    {
        Publish(Primary, "0.1.4", Msi());
        var c = Make();
        var r = await c.CheckAsync("stable", default);
        Assert.False(r["available"]!.GetValue<bool>());
        Assert.True(r["newer_installed"]!.GetValue<bool>());
        Assert.Equal("up_to_date", Error(await c.InstallAsync("stable", default)));
        Assert.Empty(_launcher.Launched);
        Assert.False(Directory.Exists(CacheRoot));
    }

    [Fact]
    public async Task A_suffixed_release_of_the_installed_numbers_is_older()
    {
        Publish(Primary, "0.1.5-beta.1", Msi(), channel: "beta");
        var r = await Make().CheckAsync("beta", default);
        Assert.False(r["available"]!.GetValue<bool>());
        Publish(Primary, "0.1.6-beta.1", Msi(), channel: "beta");
        Assert.True((await Make().CheckAsync("beta", default))["available"]!.GetValue<bool>());
    }

    [Fact]
    public async Task One_changed_byte_of_the_manifest_is_refused()
    {
        var json = Publish(Primary, "0.1.6", Msi());
        var bad = (byte[])json.Clone();
        bad[Array.IndexOf(bad, (byte)'6')] = (byte)'7';
        _http.Files[$"{Primary}/windows/stable/update.json"] = bad;
        var r = await Make().CheckAsync("stable", default);
        Assert.False(Ok(r));
        Assert.Equal("update_check_failed", Error(r));
        Assert.Contains("BadSignature", r.ToJsonString());
        Assert.Equal("update_check_failed", Error(await Make().InstallAsync("stable", default)));
        Assert.Empty(_launcher.Launched);
    }

    [Fact]
    public async Task A_manifest_signed_with_another_key_is_refused()
    {
        Publish(Primary, "0.1.6", Msi());
        RandomNumberGenerator.Fill(_seed);   // the control now trusts another public key
        var r = await Make().CheckAsync("stable", default);
        Assert.Equal("update_check_failed", Error(r));
        Assert.Contains("BadSignature", r.ToJsonString());
    }

    [Fact]
    public async Task Mirror_is_used_when_the_first_location_fails()
    {
        Publish(Mirror, "0.1.6", Msi());   // nothing under Primary: HTTP 404
        var r = await Make().CheckAsync("stable", default);
        Assert.True(Ok(r), r.ToJsonString());
        Assert.Equal($"{Mirror}/windows/stable/update.json", r["source"]!.GetValue<string>());
        Assert.Contains($"{Primary}/windows/stable/update.json", _http.Requests);
    }

    [Fact]
    public async Task Mirror_is_used_when_the_first_location_has_a_bad_signature()
    {
        Publish(Primary, "0.1.7", Msi(), sign: false);
        Publish(Mirror, "0.1.6", Msi());
        var r = await Make().CheckAsync("stable", default);
        Assert.True(Ok(r));
        Assert.Equal("0.1.6", r["latest"]!.GetValue<string>());
    }

    [Fact]
    public async Task All_locations_failing_lists_every_reason()
    {
        var r = await Make().CheckAsync("stable", default);
        Assert.Equal("update_check_failed", Error(r));
        Assert.Equal(2, r["reasons"]!.AsArray().Count);
    }

    [Fact]
    public async Task Manifest_of_another_channel_is_refused()
    {
        var json = Publish(Primary, "0.1.6", Msi(), channel: "beta");
        _http.Files[$"{Primary}/windows/stable/update.json"] = json;
        _http.Files[$"{Primary}/windows/stable/update.json.sig"] = Encoding.ASCII.GetBytes(Sign(json));
        var r = await Make().CheckAsync("stable", default);
        Assert.Equal("update_check_failed", Error(r));
        Assert.Contains("channel 'beta'", r["reasons"]![0]!.GetValue<string>(), StringComparison.Ordinal);
    }

    [Fact]
    public async Task Override_is_the_only_location_and_allows_http()
    {
        const string local = "http://192.0.2.10:8080/upd";
        Publish(local, "0.1.6", Msi(), msiUrl: "http://192.0.2.10:8080/upd/zaprett-0.1.6-x64.msi");
        Publish(Primary, "0.1.9", Msi());
        _override = local;
        var c = Make();
        var r = await c.CheckAsync("stable", default);
        Assert.True(Ok(r), r.ToJsonString());
        Assert.Equal("0.1.6", r["latest"]!.GetValue<string>());
        Assert.True(r["override"]!.GetValue<bool>());
        Assert.DoesNotContain(_http.Requests, u => u.StartsWith(Primary, StringComparison.Ordinal));
        Assert.True(Ok(await c.InstallAsync("stable", default)));
        Assert.Single(_launcher.Launched);
    }

    [Fact]
    public async Task Override_keeps_the_signature_mandatory()
    {
        const string local = "http://192.0.2.10:8080/upd";
        Publish(local, "0.1.6", Msi(), msiUrl: "http://192.0.2.10:8080/upd/zaprett-0.1.6-x64.msi", sign: false);
        _override = local;
        var r = await Make().CheckAsync("stable", default);
        Assert.Equal("update_check_failed", Error(r));
    }

    [Fact]
    public async Task Without_the_override_http_inside_the_manifest_is_refused()
    {
        Publish(Primary, "0.1.6", Msi(), msiUrl: "http://github.example/zaprett-0.1.6-x64.msi");
        var r = await Make().CheckAsync("stable", default);
        Assert.Equal("update_check_failed", Error(r));
        Assert.Contains("BadManifest", r.ToJsonString());
    }

    [Theory]
    [InlineData("ftp://192.0.2.10/upd")]
    [InlineData("not a url")]
    [InlineData("http://user:pw@192.0.2.10/upd")]
    public async Task A_broken_override_fails_instead_of_falling_back(string value)
    {
        Publish(Primary, "0.1.6", Msi());
        _override = value;
        var r = await Make().CheckAsync("stable", default);
        Assert.Equal("bad_value", Error(r));
        Assert.Empty(_http.Requests);
    }

    /* ---------- install ---------- */

    [Fact]
    public async Task Install_puts_the_checked_msi_into_the_package_cache_and_starts_the_installer()
    {
        var msi = Msi();
        Publish(Primary, "0.1.6", msi);
        var steps = new List<int>();
        var r = await Make().InstallAsync("stable", (p, _) => steps.Add(p), default);
        Assert.True(Ok(r), r.ToJsonString());
        var cached = Path.Combine(CacheRoot, "0.1.6", "zaprett-0.1.6-x64.msi");
        Assert.Equal(msi, File.ReadAllBytes(cached));
        Assert.False(File.Exists(cached + ".part"));
        var (launchedMsi, logPath) = Assert.Single(_launcher.Launched);
        Assert.Equal(cached, launchedMsi);
        Assert.StartsWith(Path.Combine(_dir.Path, "logs", "update-0.1.6-"), logPath, StringComparison.Ordinal);
        Assert.Equal(logPath, r["log"]!.GetValue<string>());
        Assert.Equal(100, steps[^1]);
        Assert.True(steps.SequenceEqual(steps.Order()));
        var state = JsonNode.Parse(File.ReadAllText(Path.Combine(RunDir, UpdateControl.StateFileName)))!;
        Assert.Equal("installing", state["state"]!.GetValue<string>());
        Assert.Equal("0.1.5", state["from"]!.GetValue<string>());
        Assert.Equal("0.1.6", state["to"]!.GetValue<string>());
    }

    [Fact]
    public async Task Msi_with_a_wrong_sha256_is_deleted_and_nothing_is_started()
    {
        var msi = Msi();
        Publish(Primary, "0.1.6", msi, sha: Convert.ToHexStringLower(SHA256.HashData(Msi(2999))));
        var r = await Make().InstallAsync("stable", default);
        Assert.Equal("bad_package", Error(r));
        Assert.Empty(_launcher.Launched);
        Assert.False(Directory.Exists(Path.Combine(CacheRoot, "0.1.6")));
        Assert.False(File.Exists(Path.Combine(RunDir, UpdateControl.StateFileName)));
    }

    [Fact]
    public async Task Msi_longer_than_the_signed_size_is_cut_off()
    {
        var msi = Msi();
        Publish(Primary, "0.1.6", msi, size: msi.Length - 1);
        var r = await Make().InstallAsync("stable", default);
        Assert.Equal("download_failed", Error(r));
        Assert.Empty(_launcher.Launched);
        Assert.False(Directory.Exists(Path.Combine(CacheRoot, "0.1.6")));
    }

    [Fact]
    public async Task Msi_shorter_than_the_signed_size_is_refused()
    {
        var msi = Msi();
        Publish(Primary, "0.1.6", msi, size: msi.Length + 1);
        Assert.Equal("bad_package", Error(await Make().InstallAsync("stable", default)));
        Assert.Empty(_launcher.Launched);
    }

    [Fact]
    public async Task A_cached_package_that_was_changed_is_downloaded_again()
    {
        var msi = Msi();
        Publish(Primary, "0.1.6", msi);
        var cached = Path.Combine(CacheRoot, "0.1.6", "zaprett-0.1.6-x64.msi");
        Directory.CreateDirectory(Path.GetDirectoryName(cached)!);
        File.WriteAllBytes(cached, Msi(100));
        Assert.True(Ok(await Make().InstallAsync("stable", default)));
        Assert.Equal(msi, File.ReadAllBytes(cached));
        Assert.Contains(_http.Requests, u => u.EndsWith(".msi", StringComparison.Ordinal));
    }

    [Fact]
    public async Task A_second_install_while_the_first_runs_is_refused()
    {
        Publish(Primary, "0.1.6", Msi());
        var c = Make();
        Assert.True(Ok(await c.InstallAsync("stable", default)));
        Assert.Equal("update_busy", Error(await c.InstallAsync("stable", default)));
        _now += TimeSpan.FromMinutes(61);
        Assert.True(Ok(await c.InstallAsync("stable", default)));
        Assert.Equal(2, _launcher.Launched.Count);
    }

    [Fact]
    public async Task Launcher_failure_is_reported_and_recorded()
    {
        Publish(Primary, "0.1.6", Msi());
        _launcher.Fail = true;
        var r = await Make().InstallAsync("stable", default);
        Assert.Equal("launch_failed", Error(r));
        var state = JsonNode.Parse(File.ReadAllText(Path.Combine(RunDir, UpdateControl.StateFileName)))!;
        Assert.Equal("failed", state["state"]!.GetValue<string>());
    }

    /* ---------- after the installer ---------- */

    private void State(string to, string log, long startedAt) =>
        File.WriteAllText(Path.Combine(Directory.CreateDirectory(RunDir).FullName, UpdateControl.StateFileName),
            new JsonObject { ["state"] = "installing", ["from"] = "0.1.5", ["to"] = to, ["log"] = log, ["started_at"] = startedAt }.ToJsonString());

    [Fact]
    public async Task New_version_records_success_deletes_the_task_and_prunes_the_cache()
    {
        var log = Path.Combine(_dir.Path, "update.log");
        File.WriteAllText(log, "MSI (s) (A8:C4) [12:00:01:000]: MainEngineThread is returning 0\r\n", Encoding.Unicode);
        State("0.1.6", log, _now.ToUnixTimeSeconds());
        Directory.CreateDirectory(Path.Combine(CacheRoot, "0.1.5"));
        Directory.CreateDirectory(Path.Combine(CacheRoot, "0.1.6"));
        var c = Make("0.1.6");
        await c.FinishPendingAsync(new FakeClock(() => _now, d => _now += d), default);
        var st = JsonNode.Parse(File.ReadAllText(Path.Combine(RunDir, UpdateControl.StateFileName)))!;
        Assert.Equal("done", st["state"]!.GetValue<string>());
        Assert.Equal(0, st["code"]!.GetValue<int>());
        Assert.Equal(1, _launcher.Cleanups);
        Assert.Equal(["0.1.6"], Directory.GetDirectories(CacheRoot).Select(Path.GetFileName));
        Assert.Equal("done", c.Notice!["install"]!["state"]!.GetValue<string>());
    }

    [Fact]
    public async Task Waits_for_the_installer_result_before_cleaning_up()
    {
        var log = Path.Combine(_dir.Path, "update.log");
        File.WriteAllText(log, "MSI (s): still working\r\n");
        State("0.1.6", log, _now.ToUnixTimeSeconds());
        int delays = 0;
        var clock = new FakeClock(() => _now, d =>
        {
            _now += d;
            if (++delays == 3)
                File.AppendAllText(log, "MSI (s) (A8:C4): MainEngineThread is returning 3010\r\n");
        });
        await Make("0.1.6").FinishPendingAsync(clock, default);
        Assert.True(delays >= 3);
        var st = JsonNode.Parse(File.ReadAllText(Path.Combine(RunDir, UpdateControl.StateFileName)))!;
        Assert.Equal("done", st["state"]!.GetValue<string>());
        Assert.Equal(3010, st["code"]!.GetValue<int>());
    }

    [Fact]
    public async Task Failed_installation_is_recorded_and_the_cache_kept()
    {
        var log = Path.Combine(_dir.Path, "update.log");
        File.WriteAllText(log, "MSI (s): MainEngineThread is returning 1603\r\n");
        State("0.1.6", log, _now.ToUnixTimeSeconds());
        Directory.CreateDirectory(Path.Combine(CacheRoot, "0.1.5"));
        var c = Make("0.1.5");
        await c.FinishPendingAsync(new FakeClock(() => _now, d => _now += d), default);
        var st = JsonNode.Parse(File.ReadAllText(Path.Combine(RunDir, UpdateControl.StateFileName)))!;
        Assert.Equal("failed", st["state"]!.GetValue<string>());
        Assert.Equal(1603, st["code"]!.GetValue<int>());
        Assert.Contains("1603", st["message"]!.GetValue<string>());
        Assert.True(Directory.Exists(Path.Combine(CacheRoot, "0.1.5")));
        Assert.Equal(1, _launcher.Cleanups);
    }

    [Fact]
    public async Task No_log_long_after_the_start_counts_as_failed()
    {
        State("0.1.6", Path.Combine(_dir.Path, "never.log"), _now.ToUnixTimeSeconds());
        await Make("0.1.5").FinishPendingAsync(new FakeClock(() => _now, d => _now += d), default);
        var st = JsonNode.Parse(File.ReadAllText(Path.Combine(RunDir, UpdateControl.StateFileName)))!;
        Assert.Equal("failed", st["state"]!.GetValue<string>());
    }

    [Fact]
    public async Task Nothing_pending_does_nothing()
    {
        await Make().FinishPendingAsync(new FakeClock(() => _now, d => _now += d), default);
        Assert.Equal(0, _launcher.Cleanups);
        Assert.Null(Make().Notice);
    }

    [Fact]
    public async Task Notice_shows_the_last_check_and_forgets_it_after_the_update()
    {
        Publish(Primary, "0.1.6", Msi());
        await Make().CheckAsync("stable", default);
        var n = Make().Notice!;   // a new instance reads update-check.json
        Assert.True(n["available"]!.GetValue<bool>());
        Assert.Equal("0.1.6", n["latest"]!.GetValue<string>());
        // the same file seen by the updated service: no longer an update
        Assert.False(Make("0.1.6").Notice!["available"]!.GetValue<bool>());
    }

    /* ---------- pieces ---------- */

    [Theory]
    [InlineData("0.1.5", "0.1.6", -1)]
    [InlineData("0.1.10", "0.1.9", 1)]
    [InlineData("1.0.0", "0.99.99", 1)]
    [InlineData("0.1.6-beta", "0.1.6", -1)]
    [InlineData("0.1.6-beta.2", "0.1.6-beta.10", -1)]
    [InlineData("0.1.6-beta.1", "0.1.6-rc.1", -1)]
    [InlineData("0.1.6-1", "0.1.6-beta", -1)]
    [InlineData("0.1.6-beta", "0.1.6-beta.1", -1)]
    [InlineData("0.1.6", "0.1.6", 0)]
    public void Versions_compare_like_semver(string a, string b, int expected)
    {
        Assert.Equal(expected, Math.Sign(UpdateVersion.Parse(a).CompareTo(UpdateVersion.Parse(b))));
        Assert.Equal(-expected, Math.Sign(UpdateVersion.Parse(b).CompareTo(UpdateVersion.Parse(a))));
    }

    [Theory]
    [InlineData("0.1")]
    [InlineData("0.1.5.0")]
    [InlineData("v0.1.5")]
    [InlineData("0.1.5-")]
    [InlineData("0.1.5-a..b")]
    public void Bad_versions_do_not_parse(string text) => Assert.False(UpdateVersion.TryParse(text, out _));

    [Fact]
    public void Task_definition_runs_msiexec_as_system_also_on_battery()
    {
        var args = ScheduledTaskLauncher.MsiexecArguments(@"C:\Program Files\Common Files\zaprett\Installer\0.1.6\zaprett-0.1.6-x64.msi",
            @"C:\ProgramData\zaprett\logs\update-0.1.6.log");
        Assert.Equal("/i \"C:\\Program Files\\Common Files\\zaprett\\Installer\\0.1.6\\zaprett-0.1.6-x64.msi\" /qn /norestart /l*v \"C:\\ProgramData\\zaprett\\logs\\update-0.1.6.log\"", args);
        var xml = XDocument.Parse(ScheduledTaskLauncher.TaskXml(@"C:\Windows\System32\msiexec.exe", args));
        XNamespace ns = "http://schemas.microsoft.com/windows/2004/02/mit/task";
        string V(string name) => xml.Descendants(ns + name).Single().Value;
        Assert.Equal("S-1-5-18", V("UserId"));
        Assert.Equal("HighestAvailable", V("RunLevel"));
        Assert.Equal("false", V("DisallowStartIfOnBatteries"));
        Assert.Equal("false", V("StopIfGoingOnBatteries"));
        Assert.Equal("PT1H", V("ExecutionTimeLimit"));
        Assert.Equal(args, V("Arguments"));
        Assert.Empty(xml.Descendants(ns + "Triggers"));
    }

    [Fact]
    public void Installer_result_is_read_from_ansi_and_unicode_logs()
    {
        var a = Path.Combine(_dir.Path, "a.log");
        File.WriteAllText(a, "x\r\nMSI (s) (1C:2C): MainEngineThread is returning 1618\r\nMSI (s): MainEngineThread is returning 0\r\n", Encoding.Latin1);
        Assert.Equal(0, UpdateControl.InstallerResult(a));
        var u = Path.Combine(_dir.Path, "u.log");
        File.WriteAllText(u, "MainEngineThread is returning 1603\r\n", Encoding.Unicode);
        Assert.Equal(1603, UpdateControl.InstallerResult(u));
        var none = Path.Combine(_dir.Path, "n.log");
        File.WriteAllText(none, "MSI (s): working\r\n");
        Assert.Null(UpdateControl.InstallerResult(none));
        Assert.Null(UpdateControl.InstallerResult(Path.Combine(_dir.Path, "missing.log")));
    }

    [Fact]
    public void Daily_check_settings_and_interval()
    {
        Assert.Equal((true, "stable"), UpdateCheckPlan.Settings(null));
        Assert.Equal((false, "beta"), UpdateCheckPlan.Settings(JsonNode.Parse("""{"update":{"check":false,"channel":"beta"}}""")!.AsObject()));
        Assert.Equal((true, "stable"), UpdateCheckPlan.Settings(JsonNode.Parse("""{"update":{"channel":"nightly"}}""")!.AsObject()));
        var now = DateTimeOffset.UtcNow;
        Assert.True(UpdateCheckPlan.Due(now, null));
        Assert.False(UpdateCheckPlan.Due(now, now.AddHours(-23)));
        Assert.True(UpdateCheckPlan.Due(now, now.AddHours(-24)));
    }

    /* ---------- CLI: update install follows the job ---------- */

    private sealed class JobClient(Queue<Func<JsonObject>> answers) : IZaprettClient
    {
        public Task<JsonObject> CallAsync(string method, JsonObject? args = null, CancellationToken ct = default)
        {
            Assert.Equal("job.status", method);
            return Task.FromResult(answers.Dequeue()());
        }

        public async IAsyncEnumerable<ServiceEvent> SubscribeAsync([System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken ct = default)
        {
            await Task.CompletedTask;
            yield break;
        }

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }

    private static JsonObject Job(string state, int pct, string msg, JsonObject? result = null) => new()
    {
        ["ok"] = true,
        ["job"] = new JsonObject { ["id"] = "j1", ["name"] = "update-install", ["state"] = state, ["progress"] = pct, ["message"] = msg, ["result"] = result },
    };

    [Fact]
    public async Task Cli_prints_the_progress_and_returns_the_result_of_the_job()
    {
        var client = new JobClient(new Queue<Func<JsonObject>>([
            () => Job("running", 5, "Downloading version 0.1.6"),
            () => Job("running", 5, "Downloading version 0.1.6"),
            () => Job("running", 50, "Downloading version 0.1.6"),
            () => Job("done", 100, "Installing", new JsonObject { ["ok"] = true, ["message"] = "Installing version 0.1.6" }),
        ]));
        var o = new StringWriter();
        var r = await CliApp.FollowJobAsync(client, "j1", null, o, CliText.Load("en"), default, TimeSpan.Zero);
        Assert.Equal("Installing version 0.1.6", r["message"]!.GetValue<string>());
        Assert.Equal(["  5% Downloading version 0.1.6", " 50% Downloading version 0.1.6"], o.ToString().Split(Environment.NewLine, StringSplitOptions.RemoveEmptyEntries));
    }

    [Fact]
    public async Task Cli_reports_a_failed_job_and_a_service_that_went_away()
    {
        var failed = new JobClient(new Queue<Func<JsonObject>>([
            () => Job("failed", 88, "bad", new JsonObject { ["ok"] = false, ["error"] = "bad_package", ["message"] = "does not match" }),
        ]));
        var r = await CliApp.FollowJobAsync(failed, "j1", null, null, CliText.Load("en"), default, TimeSpan.Zero);
        Assert.Equal("bad_package", r["error"]!.GetValue<string>());
        var gone = new JobClient(new Queue<Func<JsonObject>>([() => throw new ZaprettUnavailableException("gone")]));
        var g = await CliApp.FollowJobAsync(gone, "j1", null, null, CliText.Load("ru"), default, TimeSpan.Zero);
        Assert.True(g["ok"]!.GetValue<bool>());
        Assert.Contains("zaprett version", g["message"]!.GetValue<string>());
    }

    /* ---------- fakes ---------- */

    private sealed class FakeHttp : IUpdateHttp
    {
        public Dictionary<string, byte[]> Files { get; } = new(StringComparer.Ordinal);
        public List<string> Requests { get; } = [];

        private byte[] Get(Uri url)
        {
            Requests.Add(url.AbsoluteUri);
            return Files.TryGetValue(url.AbsoluteUri, out var b) ? b : throw new UpdateHttpException($"{url}: HTTP 404");
        }

        public Task<byte[]> GetBytesAsync(Uri url, int maxBytes, TimeSpan timeout, CancellationToken ct)
        {
            var b = Get(url);
            return b.Length > maxBytes ? throw new UpdateHttpException($"{url}: too large") : Task.FromResult(b);
        }

        public async Task DownloadAsync(Uri url, Stream target, long maxBytes, Action<long>? progress, CancellationToken ct)
        {
            var b = Get(url);
            for (int i = 0; i < b.Length; i += 1000)
            {
                int n = Math.Min(1000, b.Length - i);
                if (i + n > maxBytes)
                    throw new UpdateHttpException($"{url}: longer than the signed size {maxBytes}");
                await target.WriteAsync(b.AsMemory(i, n), ct);
                progress?.Invoke(i + n);
            }
        }
    }

    private sealed class FakeLauncher : IUpdateLauncher
    {
        public List<(string Msi, string Log)> Launched { get; } = [];
        public int Cleanups { get; private set; }
        public bool Fail { get; set; }

        public void Launch(string msiPath, string logPath)
        {
            if (Fail)
                throw new InvalidOperationException("schtasks /Create exit code 1");
            Launched.Add((msiPath, logPath));
        }

        public void Cleanup() => Cleanups++;
    }

    private sealed class FakeClock(Func<DateTimeOffset> now, Action<TimeSpan> advance) : IClock
    {
        public DateTimeOffset Now => now();

        public Task Delay(TimeSpan delay, CancellationToken ct)
        {
            advance(delay);
            return Task.CompletedTask;
        }
    }
}
