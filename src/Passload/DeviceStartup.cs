using Microsoft.Win32;
using Passload.Core;
using Windows.ApplicationModel;
using Windows.ApplicationModel.Activation;

namespace Passload;

internal static class DeviceStartup
{
    private const string TaskName = "PassloadDevices";
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

    public static bool IsStartupActivation()
    {
        if (!WindowsPackage.HasIdentity) return false;
        try { return AppInstance.GetActivatedEventArgs()?.Kind == ActivationKind.StartupTask; }
        catch (Exception ex) when (ex is System.Runtime.InteropServices.COMException or InvalidOperationException) { return false; }
    }

    public static async Task SetAsync(bool enabled)
    {
        if (WindowsPackage.HasIdentity)
        {
            var startup = await StartupTask.GetAsync(TaskName);
            if (!enabled)
            {
                if (startup.State == StartupTaskState.Enabled) startup.Disable();
                return;
            }
            var state = startup.State == StartupTaskState.Disabled ? await startup.RequestEnableAsync() : startup.State;
            if (state != StartupTaskState.Enabled) throw new InvalidOperationException(Locale.Text("DeviceStartupBlocked"));
            return;
        }
        using var run = Registry.CurrentUser.CreateSubKey(RunKey);
        var command = $"\"{Environment.ProcessPath}\" --background";
        if (enabled) run.SetValue(TaskName, command);
        else if (string.Equals(run.GetValue(TaskName) as string, command, StringComparison.OrdinalIgnoreCase))
            run.DeleteValue(TaskName, throwOnMissingValue: false);
    }
}
