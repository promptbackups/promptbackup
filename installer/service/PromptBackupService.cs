// PromptBackup's Windows service host, installed as service\PromptBackup.exe: it runs the app (Java with
// prompt-store.war) as the Windows service "PromptBackup". It replaced WinSW, so that every program file in the setup is
// built from this repository and can be signed with the project's certificate.
//
//   PromptBackup.exe         started by Windows as the service
//   PromptBackup.exe run     the same in a console window; Ctrl+C stops it
//
// Settings: the XML file next to this program with the same name (PromptBackup.xml), in the part of WinSW's format the
// setup writes: <service><id/><executable/><arguments/><workingdirectory/><env name="" value=""/>... <stoptimeout/>
// <logpath/><log><sizeThreshold/><keepFiles/></log></service>. %BASE% stands for the settings file's folder; other
// %VARIABLES% come from the environment. Other elements are ignored: how Windows runs the service (starting with
// Windows, after the database service, restarts after a failure, the account) is set by the setup
// (installer\scripts\setup-services.ps1).
//
// The app's output goes byte for byte to <logpath>\<id>.out.log and <id>.err.log, rolled by size (<id>.out.1.log is the
// newest older part); this program's own messages go to <id>.wrapper.log. To stop, the app gets Ctrl+C, so Java runs
// its shutdown hooks (Spring closes the web server and the database connections); after <stoptimeout> it is ended. The
// app runs in a job object, so it never outlives this program. When the app exits on its own, the service stops with
// an error and Windows starts it again (the setup turns that on).
//
// Built by installer\build.ps1 with the C# compiler of the .NET Framework that comes with Windows, so it is C# 5.
// Checked by installer\test\service-host.tests.ps1 and, as a real Windows service, by installer\test\setup-e2e.ps1.
using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.ServiceProcess;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Xml.Linq;

[assembly: AssemblyTitle("PromptBackup service host")]
[assembly: AssemblyDescription("Runs PromptBackup as a Windows service")]
[assembly: AssemblyProduct("PromptBackup")]
[assembly: AssemblyCompany("PromptBackup")]
[assembly: AssemblyCopyright("Copyright (C) 2026 The PromptBackup authors. GPL-3.0-or-later.")]

namespace PromptBackup.ServiceHost
{
    /// <summary>The settings file next to the program.</summary>
    public sealed class HostConfig
    {
        public string Id;
        public string Executable;
        public string Arguments = "";
        public string WorkingDirectory;
        public readonly Dictionary<string, string> Environment =
            new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        public TimeSpan StopTimeout = TimeSpan.FromSeconds(15);
        public string LogPath;
        public long LogSizeBytes = 10240L * 1024;
        public int KeepFiles = 8;

        public static HostConfig Load(string path)
        {
            string fullPath = Path.GetFullPath(path);
            string baseDir = Path.GetDirectoryName(fullPath);
            XElement root = XDocument.Load(fullPath).Root;
            if (root == null || root.Name.LocalName != "service")
            {
                throw new InvalidDataException(fullPath + ": the settings must be inside <service>");
            }
            HostConfig config = new HostConfig();
            config.Id = Required(root, "id", fullPath, baseDir);
            config.Executable = Required(root, "executable", fullPath, baseDir);
            config.Arguments = Optional(root, "arguments", baseDir) ?? "";
            config.WorkingDirectory = Optional(root, "workingdirectory", baseDir) ?? baseDir;
            config.LogPath = Optional(root, "logpath", baseDir) ?? baseDir;
            foreach (XElement env in root.Elements("env"))
            {
                string name = (string)env.Attribute("name");
                if (string.IsNullOrEmpty(name))
                {
                    throw new InvalidDataException(fullPath + ": an <env> has no name");
                }
                config.Environment[name] = Expand((string)env.Attribute("value") ?? "", baseDir);
            }
            string stopTimeout = Optional(root, "stoptimeout", baseDir);
            if (stopTimeout != null)
            {
                config.StopTimeout = ParseDuration(stopTimeout);
            }
            XElement log = root.Element("log");
            if (log != null)
            {
                string size = (string)log.Element("sizeThreshold");
                if (size != null)
                {
                    config.LogSizeBytes = long.Parse(size.Trim(), CultureInfo.InvariantCulture) * 1024;
                }
                string keep = (string)log.Element("keepFiles");
                if (keep != null)
                {
                    config.KeepFiles = int.Parse(keep.Trim(), CultureInfo.InvariantCulture);
                }
            }
            if (config.LogSizeBytes < 1024 || config.KeepFiles < 0)
            {
                throw new InvalidDataException(fullPath + ": <sizeThreshold> is in KB (at least 1), <keepFiles> at least 0");
            }
            return config;
        }

        /// <summary>"15 sec", "2 min", "1 hour", "1 day" or "500 ms"; a bare number is milliseconds (as in WinSW).</summary>
        public static TimeSpan ParseDuration(string text)
        {
            Match match = Regex.Match(text.Trim(),
                @"^(\d+(?:\.\d+)?)\s*(ms|msec|sec|secs|second|seconds|min|mins|minute|minutes|hour|hours|day|days)?$",
                RegexOptions.IgnoreCase);
            if (!match.Success)
            {
                throw new FormatException("Not a duration: \"" + text + "\" (write it like \"15 sec\")");
            }
            double value = double.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture);
            string unit = match.Groups[2].Value.ToLowerInvariant();
            if (unit.StartsWith("sec")) return TimeSpan.FromSeconds(value);
            if (unit.StartsWith("min")) return TimeSpan.FromMinutes(value);
            if (unit.StartsWith("hour")) return TimeSpan.FromHours(value);
            if (unit.StartsWith("day")) return TimeSpan.FromDays(value);
            return TimeSpan.FromMilliseconds(value);
        }

        public static string Expand(string text, string baseDir)
        {
            string withBase = Regex.Replace(text, "%BASE%", baseDir.Replace("$", "$$"), RegexOptions.IgnoreCase);
            return System.Environment.ExpandEnvironmentVariables(withBase);
        }

        private static string Required(XElement root, string name, string path, string baseDir)
        {
            string value = Optional(root, name, baseDir);
            if (string.IsNullOrEmpty(value))
            {
                throw new InvalidDataException(path + ": <" + name + "> is missing");
            }
            return value;
        }

        private static string Optional(XElement root, string name, string baseDir)
        {
            XElement element = root.Element(name);
            return element == null ? null : Expand(element.Value.Trim(), baseDir);
        }
    }

    /// <summary>A log file that keeps the bytes it gets and rolls by size: name.log, then name.1.log (newest) to
    /// name.N.log.</summary>
    public sealed class RollingLog : IDisposable
    {
        private readonly string path;
        private readonly long maxBytes;
        private readonly int keepFiles;
        private readonly object gate = new object();
        private FileStream stream;

        public RollingLog(string path, long maxBytes, int keepFiles)
        {
            this.path = path;
            this.maxBytes = maxBytes;
            this.keepFiles = keepFiles;
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            Open();
        }

        public static string Part(string path, int number)
        {
            return Path.Combine(Path.GetDirectoryName(path),
                Path.GetFileNameWithoutExtension(path) + "." + number + Path.GetExtension(path));
        }

        public void Write(byte[] buffer, int count)
        {
            lock (gate)
            {
                if (stream == null) return;
                if (stream.Length > 0 && stream.Length + count > maxBytes) Roll();
                stream.Write(buffer, 0, count);
                stream.Flush();
            }
        }

        public void WriteLine(string text)
        {
            byte[] bytes = Encoding.UTF8.GetBytes(text + "\r\n");
            Write(bytes, bytes.Length);
        }

        public void Dispose()
        {
            lock (gate)
            {
                if (stream != null)
                {
                    stream.Dispose();
                    stream = null;
                }
            }
        }

        private void Open()
        {
            stream = new FileStream(path, FileMode.Append, FileAccess.Write, FileShare.ReadWrite | FileShare.Delete);
        }

        private void Roll()
        {
            stream.Dispose();
            try
            {
                if (keepFiles == 0)
                {
                    File.Delete(path);
                }
                else
                {
                    string oldest = Part(path, keepFiles);
                    if (File.Exists(oldest)) File.Delete(oldest);
                    for (int i = keepFiles - 1; i >= 1; i--)
                    {
                        string part = Part(path, i);
                        if (File.Exists(part)) File.Move(part, Part(path, i + 1));
                    }
                    File.Move(path, Part(path, 1));
                }
            }
            catch (IOException)
            {
                // someone holds a part open without sharing it: keep writing to the current file
            }
            catch (UnauthorizedAccessException)
            {
            }
            Open();
        }
    }

    /// <summary>Starts the app, keeps its output, and stops it: Ctrl+C first, then (after the stop timeout) by force.
    /// </summary>
    public sealed class AppRunner : IDisposable
    {
        private readonly HostConfig config;
        private readonly RollingLog wrapperLog;
        private readonly ManualResetEvent exitedOnItsOwn = new ManualResetEvent(false);
        private RollingLog outLog;
        private RollingLog errLog;
        private Process process;
        private IntPtr job = IntPtr.Zero;
        private Thread outPump;
        private Thread errPump;
        private volatile bool stopping;
        private int lastExitCode;

        /// <summary>Raised (on another thread) when the app exits without being asked to; gets its exit code.</summary>
        public event Action<int> ExitedUnexpectedly;

        public AppRunner(HostConfig config)
        {
            this.config = config;
            wrapperLog = Log(".wrapper.log");
        }

        /// <summary>Set when the app exits without being asked to.</summary>
        public WaitHandle ExitedOnItsOwn { get { return exitedOnItsOwn; } }

        public int LastExitCode { get { return lastExitCode; } }

        public int ProcessId { get { return process == null ? 0 : process.Id; } }

        public void Note(string message)
        {
            wrapperLog.WriteLine(DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff", CultureInfo.InvariantCulture) + " " +
                message);
        }

        public void Start()
        {
            ProcessStartInfo info = new ProcessStartInfo(config.Executable, config.Arguments);
            info.WorkingDirectory = config.WorkingDirectory;
            info.UseShellExecute = false;
            info.CreateNoWindow = true; // a console of its own, without a window: Ctrl+C can be sent to it alone
            info.RedirectStandardOutput = true;
            info.RedirectStandardError = true;
            foreach (KeyValuePair<string, string> variable in config.Environment)
            {
                info.EnvironmentVariables[variable.Key] = variable.Value;
            }
            outLog = Log(".out.log");
            errLog = Log(".err.log");
            process = new Process();
            process.StartInfo = info;
            process.EnableRaisingEvents = true;
            process.Exited += OnExited;
            Note("Starting " + config.Executable + " " + config.Arguments + " in " + config.WorkingDirectory);
            Native.ListenToCtrlC(); // the app inherits whether Ctrl+C is ignored: it must not be
            process.Start();
            job = Native.CreateKillOnCloseJob();
            if (job == IntPtr.Zero || !Native.AssignProcessToJobObject(job, process.Handle))
            {
                Note("Could not put the app in a job object (error " + Marshal.GetLastWin32Error() +
                    "): it may outlive this program");
            }
            outPump = Pump(process.StandardOutput.BaseStream, outLog, "out");
            errPump = Pump(process.StandardError.BaseStream, errLog, "err");
            Note("Started the app, process " + process.Id);
        }

        /// <summary>Stops the app and returns its exit code; nothing to do when it has already exited.</summary>
        public int Stop()
        {
            stopping = true;
            if (process == null) return 0;
            if (!process.HasExited)
            {
                Note("Stopping the app: Ctrl+C, then up to " + config.StopTimeout.TotalSeconds + " s");
                bool sent = Native.SendCtrlC(process.Id);
                if (!sent)
                {
                    Note("Could not send Ctrl+C (error " + Marshal.GetLastWin32Error() + ")");
                }
                if (!sent || !process.WaitForExit((int)Math.Min(config.StopTimeout.TotalMilliseconds, int.MaxValue)))
                {
                    Note("The app did not stop in time: ending it");
                    EndByForce();
                    process.WaitForExit(10000);
                }
            }
            DrainPumps();
            lastExitCode = SafeExitCode();
            Note("The app has stopped (exit code " + lastExitCode + ")");
            return lastExitCode;
        }

        public void Dispose()
        {
            if (job != IntPtr.Zero)
            {
                Native.CloseHandle(job); // ends the app too, if it is still running
                job = IntPtr.Zero;
            }
            if (process != null) process.Dispose();
            if (outLog != null) outLog.Dispose();
            if (errLog != null) errLog.Dispose();
            wrapperLog.Dispose();
        }

        private RollingLog Log(string suffix)
        {
            return new RollingLog(Path.Combine(config.LogPath, config.Id + suffix), config.LogSizeBytes, config.KeepFiles);
        }

        private void OnExited(object sender, EventArgs e)
        {
            if (stopping) return;
            DrainPumps();
            lastExitCode = SafeExitCode();
            if (stopping) return;
            Note("The app stopped on its own (exit code " + lastExitCode + ")");
            exitedOnItsOwn.Set();
            Action<int> handler = ExitedUnexpectedly;
            if (handler != null) handler(lastExitCode);
        }

        private void EndByForce()
        {
            if (job != IntPtr.Zero && Native.TerminateJobObject(job, 1)) return;
            try
            {
                process.Kill();
            }
            catch (InvalidOperationException)
            {
            }
            catch (Win32Exception)
            {
            }
        }

        private void DrainPumps()
        {
            if (outPump != null) outPump.Join(5000);
            if (errPump != null) errPump.Join(5000);
        }

        private int SafeExitCode()
        {
            try
            {
                return process.ExitCode;
            }
            catch (InvalidOperationException)
            {
                return -1;
            }
        }

        private static Thread Pump(Stream source, RollingLog target, string name)
        {
            Thread thread = new Thread(delegate()
            {
                byte[] buffer = new byte[8192];
                try
                {
                    int read;
                    while ((read = source.Read(buffer, 0, buffer.Length)) > 0)
                    {
                        target.Write(buffer, read);
                    }
                }
                catch (IOException)
                {
                }
                catch (ObjectDisposedException)
                {
                }
            });
            thread.IsBackground = true;
            thread.Name = "PromptBackup " + name;
            thread.Start();
            return thread;
        }
    }

    /// <summary>The Windows service: starts the app with the service and stops it with the service.</summary>
    public sealed class HostService : ServiceBase
    {
        private const int ErrorProcessAborted = 1067; // "The process terminated unexpectedly."
        private readonly HostConfig config;
        private AppRunner runner;

        public HostService(HostConfig config)
        {
            this.config = config;
            ServiceName = config.Id;
            CanStop = true;
            CanShutdown = true;
            AutoLog = false;
        }

        protected override void OnStart(string[] args)
        {
            runner = new AppRunner(config);
            runner.ExitedUnexpectedly += delegate(int code)
            {
                // Stop with an error: Windows then starts the service again (failure actions, set by the setup).
                ExitCode = ErrorProcessAborted;
                ThreadPool.QueueUserWorkItem(delegate { Stop(); });
            };
            try
            {
                runner.Start();
            }
            catch (Exception e)
            {
                runner.Note("Could not start the app: " + e.Message);
                throw;
            }
        }

        protected override void OnStop()
        {
            AppRunner current = runner;
            runner = null;
            if (current == null) return;
            RequestAdditionalTime((int)config.StopTimeout.TotalMilliseconds + 15000);
            current.Stop();
            current.Dispose();
        }

        protected override void OnShutdown()
        {
            OnStop();
        }
    }

    public static class Program
    {
        public static int Main(string[] args)
        {
            string settings = Path.ChangeExtension(Assembly.GetExecutingAssembly().Location, ".xml");
            HostConfig config;
            try
            {
                config = HostConfig.Load(settings);
            }
            catch (Exception e)
            {
                Console.Error.WriteLine("PromptBackup service: cannot read " + settings + ": " + e.Message);
                return 1;
            }
            if (args.Length > 0 && string.Equals(args[0], "run", StringComparison.OrdinalIgnoreCase))
            {
                return RunInConsole(config);
            }
            if (System.Environment.UserInteractive)
            {
                Console.Error.WriteLine("This is the PromptBackup service; Windows starts it. To try it in this window: " +
                    "PromptBackup.exe run");
                return 2;
            }
            ServiceBase.Run(new HostService(config));
            return 0;
        }

        /// <summary>Runs the app until Ctrl+C (or until it exits on its own) and returns its exit code.</summary>
        public static int RunInConsole(HostConfig config)
        {
            using (AppRunner runner = new AppRunner(config))
            {
                ManualResetEvent stop = new ManualResetEvent(false);
                Console.CancelKeyPress += delegate(object sender, ConsoleCancelEventArgs e)
                {
                    e.Cancel = true;
                    stop.Set();
                };
                runner.Start();
                Console.WriteLine("PromptBackup is running (process " + runner.ProcessId + "). Ctrl+C stops it. Logs: " +
                    config.LogPath);
                WaitHandle.WaitAny(new WaitHandle[] { stop, runner.ExitedOnItsOwn });
                return runner.Stop();
            }
        }
    }

    internal static class Native
    {
        private const uint CtrlCEvent = 0;
        private const int JobObjectExtendedLimitInformation = 9;
        private const uint JobObjectLimitKillOnJobClose = 0x2000;
        private static readonly object ConsoleGate = new object();

        /// <summary>Ctrl+C reaches every process attached to a console, so attach to the app's console alone, ignore
        /// Ctrl+C here (for good: this program is stopping), send it, and detach.</summary>
        public static bool SendCtrlC(int processId)
        {
            lock (ConsoleGate)
            {
                FreeConsole();
                if (!AttachConsole((uint)processId)) return false;
                try
                {
                    SetConsoleCtrlHandler(IntPtr.Zero, true);
                    return GenerateConsoleCtrlEvent(CtrlCEvent, 0);
                }
                finally
                {
                    FreeConsole();
                }
            }
        }

        /// <summary>Turns off "ignore Ctrl+C" for this program, so the app it starts next inherits Ctrl+C handling.
        /// </summary>
        public static void ListenToCtrlC()
        {
            SetConsoleCtrlHandler(IntPtr.Zero, false);
        }

        /// <summary>A job object that ends its processes when its last handle closes, so also when this program
        /// crashes. IntPtr.Zero when Windows refuses one.</summary>
        public static IntPtr CreateKillOnCloseJob()
        {
            IntPtr job = CreateJobObject(IntPtr.Zero, null);
            if (job == IntPtr.Zero) return job;
            JobObjectExtendedLimit limits = new JobObjectExtendedLimit();
            limits.BasicLimitInformation.LimitFlags = JobObjectLimitKillOnJobClose;
            if (!SetInformationJobObject(job, JobObjectExtendedLimitInformation, ref limits,
                (uint)Marshal.SizeOf(typeof(JobObjectExtendedLimit))))
            {
                CloseHandle(job);
                return IntPtr.Zero;
            }
            return job;
        }

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool AttachConsole(uint processId);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool FreeConsole();

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool SetConsoleCtrlHandler(IntPtr handler, bool add);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool GenerateConsoleCtrlEvent(uint ctrlEvent, uint processGroupId);

        [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
        private static extern IntPtr CreateJobObject(IntPtr attributes, string name);

        [DllImport("kernel32.dll", SetLastError = true)]
        private static extern bool SetInformationJobObject(IntPtr job, int infoClass, ref JobObjectExtendedLimit info,
            uint length);

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool TerminateJobObject(IntPtr job, uint exitCode);

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool CloseHandle(IntPtr handle);

        [StructLayout(LayoutKind.Sequential)]
        private struct JobObjectBasicLimit
        {
            public long PerProcessUserTimeLimit;
            public long PerJobUserTimeLimit;
            public uint LimitFlags;
            public UIntPtr MinimumWorkingSetSize;
            public UIntPtr MaximumWorkingSetSize;
            public uint ActiveProcessLimit;
            public UIntPtr Affinity;
            public uint PriorityClass;
            public uint SchedulingClass;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct IoCounters
        {
            public ulong ReadOperationCount;
            public ulong WriteOperationCount;
            public ulong OtherOperationCount;
            public ulong ReadTransferCount;
            public ulong WriteTransferCount;
            public ulong OtherTransferCount;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct JobObjectExtendedLimit
        {
            public JobObjectBasicLimit BasicLimitInformation;
            public IoCounters IoInfo;
            public UIntPtr ProcessMemoryLimit;
            public UIntPtr JobMemoryLimit;
            public UIntPtr PeakProcessMemoryUsed;
            public UIntPtr PeakJobMemoryUsed;
        }
    }
}
