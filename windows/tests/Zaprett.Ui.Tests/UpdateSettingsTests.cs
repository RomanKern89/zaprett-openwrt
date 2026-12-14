using System.Text.Json.Nodes;
using Zaprett.Ui.Core.DevFakes;
using Zaprett.Ui.Core.Loc;
using Zaprett.Ui.Core.Services;
using Zaprett.Ui.Core.ViewModels;

namespace Zaprett.Ui.Tests;

/// <summary>Beta 0.1.0: the service cannot update the program (UpdateControlStub → not_supported); the settings then
/// show how to update by hand instead of a channel and a "Check now" that do nothing.</summary>
public sealed class UpdateSettingsTests
{
    private static JsonObject Answer(string method, string? updateCheck) => method switch
    {
        "settings.get" => Make.Json("""{"ok":true,"settings":{"main":{},"update":{"channel":"stable","check":true}}}"""),
        "update.check" when updateCheck != null => Make.Json(updateCheck),
        _ => Make.Json("""{"ok":true}"""),
    };

    private static async Task<(SettingsViewModel Vm, ScriptedClient Client, AppState State)> Load(string? updateCheck, AppState? shared = null)
    {
        L.SetLanguage("ru");
        var client = new ScriptedClient((m, _) => Answer(m, updateCheck));
        var state = shared ?? new AppState(client, new FakePlatform(), UiPrefs.Load(null));
        var vm = new SettingsViewModel(state, null);
        await vm.LoadAsync();
        return (vm, client, state);
    }

    [Fact]
    public async Task Not_supported_hides_channel_and_check_and_shows_the_releases_page()
    {
        var (vm, _, _) = await Load("""{"ok":false,"error":"not_supported","message":"Program updates are not available in this build"}""");
        Assert.False(vm.UpdatesSupported);
        Assert.False(vm.ShowUpdateControls);
        Assert.True(vm.ShowUpdatesUnavailable);
        Assert.Equal("https://github.com/RomanKern89/zaprett-openwrt/releases", vm.ReleasesUri.AbsoluteUri);
        Assert.Contains("скачайте новый установщик", L.T("Settings.Update.ManualText"), StringComparison.Ordinal);
        Assert.False(vm.HasMessage);
    }

    [Fact]
    public async Task Working_updates_keep_the_controls()
    {
        var (vm, _, _) = await Load("""{"ok":true,"current":"0.2.0","latest":"0.3.0","update_available":true}""");
        Assert.True(vm.UpdatesSupported);
        Assert.True(vm.ShowUpdateControls);
        Assert.False(vm.ShowUpdatesUnavailable);
        Assert.True(vm.UpdateAvailable);
        Assert.Equal(L.F("Settings.Update.AvailableFrom", "0.3.0", "0.2.0"), vm.UpdateText);
    }

    [Fact]
    public async Task A_failed_check_is_not_taken_for_missing_updates()
    {
        var (vm, _, _) = await Load("""{"ok":false,"error":"download_failed","message":"no network"}""");
        Assert.True(vm.ShowUpdateControls);
        Assert.False(vm.ShowUpdatesUnavailable);
    }

    [Fact]
    public async Task The_service_is_asked_once_per_session()
    {
        var (_, client, state) = await Load("""{"ok":false,"error":"not_supported"}""");
        Assert.Single(client.Calls, c => c.Method == "update.check");
        var second = new SettingsViewModel(state, null);
        await second.LoadAsync();
        Assert.True(second.ShowUpdatesUnavailable);
        Assert.Single(client.Calls, c => c.Method == "update.check");
    }

    [Fact]
    public async Task The_fake_behaves_like_the_service_of_0_1_0()
    {
        await using var fake = new FakeZaprettClient { JobSeconds = 0.01 };
        var r = await fake.CallAsync("update.check", new JsonObject { ["lang"] = "ru" });
        Assert.False(r["ok"]!.GetValue<bool>());
        Assert.Equal("not_supported", r["error"]!.GetValue<string>());
    }

    [Fact]
    public void Settings_page_binds_the_update_cards_to_the_answer_of_the_service()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir != null && !File.Exists(Path.Combine(dir.FullName, "Zaprett.slnx")))
            dir = dir.Parent;
        var xaml = File.ReadAllText(Path.Combine(dir!.FullName, "src", "Zaprett.Ui", "Views", "SettingsPage.xaml"));
        var channel = xaml.IndexOf("Settings.Channel')", StringComparison.Ordinal);
        var check = xaml.IndexOf("Settings.CheckUpdates')", StringComparison.Ordinal);
        var manual = xaml.IndexOf("Settings.Update.ManualTitle')", StringComparison.Ordinal);
        Assert.True(channel > 0 && check > 0 && manual > 0);
        string Card(int at) => xaml[xaml.LastIndexOf("<ui:SettingCard", at, StringComparison.Ordinal)..xaml.IndexOf('>', at)];
        Assert.Contains("Vm.ShowUpdateControls", Card(channel), StringComparison.Ordinal);
        Assert.Contains("Vm.ShowUpdateControls", Card(check), StringComparison.Ordinal);
        Assert.Contains("Vm.ShowUpdatesUnavailable", Card(manual), StringComparison.Ordinal);
        Assert.Contains("NavigateUri=\"{x:Bind Vm.ReleasesUri}\"", xaml, StringComparison.Ordinal);
    }

    /* ---------- 0.1.5: the service updates the program ---------- */

    private sealed class UpdateService
    {
        public Queue<JsonObject> Jobs { get; } = new();
        public JsonObject? Status { get; set; }

        public JsonObject Answer(string method, JsonObject? args) => method switch
        {
            "settings.get" => Make.Json("""{"ok":true,"settings":{"main":{},"update":{"channel":"stable","check":true}}}"""),
            "update.check" => Make.Json("""{"ok":true,"current":"0.1.5","latest":"0.1.6","available":true,"update_available":true}"""),
            "update.install" => Make.Json("""{"ok":true,"job":{"id":"u1","name":"update-install"}}"""),
            "job.status" => new JsonObject { ["ok"] = true, ["job"] = Jobs.Count > 1 ? Jobs.Dequeue() : Jobs.Peek().DeepClone() },
            "status" or "page" => Status?.DeepClone().AsObject() ?? Make.Json("""{"ok":true}"""),
            _ => Make.Json("""{"ok":true}"""),
        };
    }

    private static JsonObject UJob(string state, int pct, string msg, string? error = null) => new()
    {
        ["id"] = "u1", ["name"] = "update-install", ["state"] = state, ["progress"] = pct, ["message"] = msg,
        ["result"] = error == null ? new JsonObject { ["ok"] = true } : new JsonObject { ["ok"] = false, ["error"] = error, ["message"] = msg },
    };

    [Fact]
    public async Task Available_update_names_both_versions_and_installs_with_progress()
    {
        L.SetLanguage("ru");
        var svc = new UpdateService();
        svc.Jobs.Enqueue(UJob("running", 40, "Загрузка версии 0.1.6"));
        svc.Jobs.Enqueue(UJob("done", 100, "Установка версии 0.1.6 запущена"));
        var client = new ScriptedClient(svc.Answer);
        var state = new AppState(client, new FakePlatform(), UiPrefs.Load(null)) { JobPoll = TimeSpan.FromMilliseconds(1) };
        var vm = new SettingsViewModel(state, null);
        await vm.LoadAsync();
        Assert.True(vm.ShowUpdateControls);
        Assert.True(vm.UpdateAvailable);
        Assert.Equal(L.F("Settings.Update.AvailableFrom", "0.1.6", "0.1.5"), vm.UpdateText);
        var texts = new List<string>();
        vm.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(SettingsViewModel.UpdateText))
                texts.Add(vm.UpdateText);
        };
        await vm.InstallUpdateCommand.ExecuteAsync(null);
        Assert.Contains(L.F("Settings.Update.Progress", 40, "Загрузка версии 0.1.6"), texts);
        Assert.Equal(L.T("Settings.Update.Installing"), vm.UpdateText);
        Assert.False(vm.UpdateAvailable);
        Assert.False(vm.HasMessage);
        Assert.Single(client.Calls, c => c.Method == "update.install");
    }

    [Fact]
    public async Task A_failed_install_is_shown_as_an_install_error()
    {
        L.SetLanguage("en");
        var svc = new UpdateService();
        svc.Jobs.Enqueue(UJob("failed", 88, "The downloaded file does not match", "bad_package"));
        var state = new AppState(new ScriptedClient(svc.Answer), new FakePlatform(), UiPrefs.Load(null)) { JobPoll = TimeSpan.FromMilliseconds(1) };
        var vm = new SettingsViewModel(state, null);
        await vm.LoadAsync();
        await vm.InstallUpdateCommand.ExecuteAsync(null);
        Assert.True(vm.HasMessage);
        Assert.Equal(L.T("Settings.Err.UpdateInstall"), vm.MessageTitle);
        Assert.True(vm.UpdateAvailable);
    }

    [Fact]
    public async Task A_failed_last_update_is_told_in_the_settings()
    {
        L.SetLanguage("en");
        var svc = new UpdateService
        {
            Status = Make.Json("""{"ok":true,"running":true,"update":{"current":"0.1.5","install":{"state":"failed","version":"0.1.6","message":"msiexec exit code 1603","log":"C:\\ProgramData\\zaprett\\logs\\update-0.1.6.log"}}}"""),
        };
        var state = new AppState(new ScriptedClient(svc.Answer), new FakePlatform(), UiPrefs.Load(null));
        await state.RefreshAsync();
        var vm = new SettingsViewModel(state, null);
        await vm.LoadAsync();
        Assert.Contains("1603", vm.UpdateText, StringComparison.Ordinal);
        Assert.Contains("update-0.1.6.log", vm.UpdateText, StringComparison.Ordinal);
    }

    [Fact]
    public async Task New_version_from_the_daily_check_is_told_once_per_version()
    {
        L.SetLanguage("ru");
        var svc = new UpdateService { Status = Make.Json("""{"ok":true,"running":true,"update":{"current":"0.1.5","latest":"0.1.6","available":true}}""") };
        var platform = new FakePlatform();
        var prefsPath = Path.Combine(Path.GetTempPath(), "zaprett-ui-test-" + Guid.NewGuid().ToString("N") + ".json");
        try
        {
            var state = new AppState(new ScriptedClient(svc.Answer), platform, UiPrefs.Load(prefsPath));
            await state.RefreshAsync();
            await state.RefreshAsync();
            var (title, text) = Assert.Single(platform.Notifications);
            Assert.Equal(L.T("Toast.Update.Title"), title);
            Assert.Contains("0.1.6", text, StringComparison.Ordinal);
            // the next sign-in: the same version is not told again, a newer one is
            var again = new AppState(new ScriptedClient(svc.Answer), platform, UiPrefs.Load(prefsPath));
            await again.RefreshAsync();
            Assert.Single(platform.Notifications);
            svc.Status = Make.Json("""{"ok":true,"running":true,"update":{"current":"0.1.5","latest":"0.1.7","available":true}}""");
            await again.RefreshAsync();
            Assert.Equal(2, platform.Notifications.Count);
            // nothing to tell when the check found nothing new
            svc.Status = Make.Json("""{"ok":true,"running":true,"update":{"current":"0.1.7","latest":"0.1.7","available":false}}""");
            await new AppState(new ScriptedClient(svc.Answer), platform, UiPrefs.Load(null)).RefreshAsync();
            Assert.Equal(2, platform.Notifications.Count);
        }
        finally
        {
            File.Delete(prefsPath);
        }
    }
}
