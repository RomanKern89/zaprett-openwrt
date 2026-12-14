using System.Diagnostics;
using System.Text;
using System.Xml;

namespace Zaprett.Service.Update;

/// <summary>Starts the downloaded MSI so that the installation outlives the service it replaces.</summary>
public interface IUpdateLauncher
{
    /// <summary>Starts "msiexec /i &lt;msi&gt; /qn" with a verbose log and returns at once; throws when it could not.</summary>
    void Launch(string msiPath, string logPath);

    /// <summary>Removes what <see cref="Launch"/> left behind (best effort, never throws).</summary>
    void Cleanup();
}

/// <summary>
/// msiexec runs from a one-shot scheduled task \zaprett-update as LocalSystem, not as a child of the service:
/// the installer's ZaprettPrepare stops the service and replaces zaprett-svc.exe, and a child process could be ended
/// with it (and would inherit its handles); a task is started by the Task Scheduler service, outside the service's
/// process tree, with the full SYSTEM token and in no user session. The task has no trigger (started once with
/// "schtasks /Run"), may run on battery power (the defaults of "schtasks /Create /TR" would not start it there) and is
/// limited to one hour. The service of the new version deletes it once the installation has finished
/// (<see cref="UpdateControl"/>); a real removal of zaprett deletes it too (installer-actions.ps1).
/// </summary>
public sealed class ScheduledTaskLauncher(string runDir, Action<string>? log = null) : IUpdateLauncher
{
    public const string TaskName = @"\zaprett-update";
    private static readonly TimeSpan ToolTimeout = TimeSpan.FromSeconds(30);

    private static string System32 => Environment.GetFolderPath(Environment.SpecialFolder.System);

    public void Launch(string msiPath, string logPath)
    {
        foreach (var p in new[] { msiPath, logPath })
            if (p.Contains('"', StringComparison.Ordinal) || !Path.IsPathFullyQualified(p))
                throw new ArgumentException($"not a usable path: {p}");
        var xmlPath = Path.Combine(runDir, "update-task.xml");
        Directory.CreateDirectory(runDir);
        File.WriteAllText(xmlPath, TaskXml(Path.Combine(System32, "msiexec.exe"), MsiexecArguments(msiPath, logPath)), new UnicodeEncoding(false, true));
        try
        {
            Run("/Create", "/TN", TaskName, "/XML", xmlPath, "/F");
            Run("/Run", "/TN", TaskName);
        }
        finally
        {
            try
            {
                File.Delete(xmlPath);
            }
            catch (IOException)
            {
            }
        }
        log?.Invoke($"update: task {TaskName} started: msiexec {MsiexecArguments(msiPath, logPath)}");
    }

    public void Cleanup()
    {
        try
        {
            var r = RunRaw("/Delete", "/TN", TaskName, "/F");
            if (r.Code == 0)
                log?.Invoke($"update: task {TaskName} deleted");
        }
        catch (Exception e) when (e is InvalidOperationException or System.ComponentModel.Win32Exception or IOException)
        {
            log?.Invoke($"update: could not delete the task {TaskName}: {e.Message}");
        }
    }

    /// <summary>Quiet install of the new version with a verbose log; REBOOT=ReallySuppress is set by the package itself
    /// for quiet runs, /norestart says the same on the command line.</summary>
    public static string MsiexecArguments(string msiPath, string logPath) => $"/i \"{msiPath}\" /qn /norestart /l*v \"{logPath}\"";

    /// <summary>Task Scheduler 1.2 definition: LocalSystem, highest rights, no trigger, battery allowed, one hour at most.</summary>
    public static string TaskXml(string command, string arguments)
    {
        const string ns = "http://schemas.microsoft.com/windows/2004/02/mit/task";
        var sb = new StringBuilder();
        using (var w = XmlWriter.Create(sb, new XmlWriterSettings { Indent = true, OmitXmlDeclaration = false }))
        {
            w.WriteStartDocument();
            w.WriteStartElement("Task", ns);
            w.WriteAttributeString("version", "1.2");
            w.WriteStartElement("RegistrationInfo", ns);
            w.WriteElementString("Description", ns, "zaprett: installs a program update once (created by the zaprett service)");
            w.WriteEndElement();
            w.WriteStartElement("Principals", ns);
            w.WriteStartElement("Principal", ns);
            w.WriteAttributeString("id", "Author");
            w.WriteElementString("UserId", ns, "S-1-5-18");
            w.WriteElementString("RunLevel", ns, "HighestAvailable");
            w.WriteEndElement();
            w.WriteEndElement();
            w.WriteStartElement("Settings", ns);
            foreach (var (k, v) in new[]
            {
                ("MultipleInstancesPolicy", "IgnoreNew"), ("DisallowStartIfOnBatteries", "false"), ("StopIfGoingOnBatteries", "false"),
                ("AllowHardTerminate", "true"), ("StartWhenAvailable", "false"), ("RunOnlyIfNetworkAvailable", "false"),
                ("AllowStartOnDemand", "true"), ("Enabled", "true"), ("Hidden", "false"), ("RunOnlyIfIdle", "false"),
                ("WakeToRun", "false"), ("ExecutionTimeLimit", "PT1H"), ("Priority", "7"),
            })
                w.WriteElementString(k, ns, v);
            w.WriteEndElement();
            w.WriteStartElement("Actions", ns);
            w.WriteAttributeString("Context", "Author");
            w.WriteStartElement("Exec", ns);
            w.WriteElementString("Command", ns, command);
            w.WriteElementString("Arguments", ns, arguments);
            w.WriteEndElement();
            w.WriteEndElement();
            w.WriteEndElement();
            w.WriteEndDocument();
        }
        // the StringBuilder writer declares utf-16, which is what the file is written in
        return sb.ToString();
    }

    private static void Run(params string[] args)
    {
        var r = RunRaw(args);
        if (r.Code != 0)
            throw new InvalidOperationException($"schtasks {args[0]} exit code {r.Code}: {r.Output.Trim()}");
    }

    private static (int Code, string Output) RunRaw(params string[] args)
    {
        var psi = new ProcessStartInfo(Path.Combine(System32, "schtasks.exe"))
        {
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
        };
        foreach (var a in args)
            psi.ArgumentList.Add(a);
        using var p = Process.Start(psi) ?? throw new InvalidOperationException("schtasks did not start");
        var stdout = p.StandardOutput.ReadToEndAsync();
        var stderr = p.StandardError.ReadToEndAsync();
        if (!p.WaitForExit(ToolTimeout))
        {
            try
            {
                p.Kill();
            }
            catch (InvalidOperationException)
            {
            }
            throw new InvalidOperationException($"schtasks {args[0]} did not finish in {ToolTimeout.TotalSeconds:0} s");
        }
        p.WaitForExit();
        return (p.ExitCode, stdout.Result + stderr.Result);
    }
}
