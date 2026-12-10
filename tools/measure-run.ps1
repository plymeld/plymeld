# One measured run of a command on Windows, for tools/bench-native.sh under Git's bash (PowerShell 7).
# usage: pwsh -NoProfile -File tools/measure-run.ps1 <result file> <command file>
#   the command file names the executable on its first line and one argument on each further line (so no argument is
#   read again by a shell); the command's output goes where this script's goes. The result file gets one line:
#   "<wall s> <cpu s> <peak resident KB> <exit status>", the CPU time user and kernel, the peak resident memory the
#   process's peak working set, read from its handle once it has exited.
param([Parameter(Mandatory)][string]$Result, [Parameter(Mandatory)][string]$Command)
$ErrorActionPreference = 'Stop'
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class PlymeldPeakMemory {
    [StructLayout(LayoutKind.Sequential)]
    struct Counters {
        public uint cb; public uint PageFaultCount; public UIntPtr PeakWorkingSetSize; public UIntPtr WorkingSetSize;
        public UIntPtr QuotaPeakPagedPoolUsage; public UIntPtr QuotaPagedPoolUsage; public UIntPtr QuotaPeakNonPagedPoolUsage;
        public UIntPtr QuotaNonPagedPoolUsage; public UIntPtr PagefileUsage; public UIntPtr PeakPagefileUsage;
    }
    [DllImport("psapi.dll", SetLastError = true)]
    static extern bool GetProcessMemoryInfo(IntPtr process, out Counters counters, uint size);
    public static ulong PeakWorkingSet(IntPtr process) {
        Counters c;
        uint size = (uint)Marshal.SizeOf(typeof(Counters));
        if (!GetProcessMemoryInfo(process, out c, size)) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());
        return (ulong)c.PeakWorkingSetSize;
    }
}
'@
$lines = @(Get-Content -LiteralPath $Command)
$start = [System.Diagnostics.ProcessStartInfo]::new($lines[0])
foreach ($a in ($lines | Select-Object -Skip 1)) { $start.ArgumentList.Add($a) }
$start.UseShellExecute = $false
$clock = [System.Diagnostics.Stopwatch]::StartNew()
$process = [System.Diagnostics.Process]::Start($start)
# the handle, taken now and held, keeps the exited process's counters readable
$handle = $process.Handle
$process.WaitForExit()
$clock.Stop()
$peakKb = [PlymeldPeakMemory]::PeakWorkingSet($handle) / 1024
$line = [string]::Format([System.Globalization.CultureInfo]::InvariantCulture, '{0:F3} {1:F2} {2:F0} {3}',
    $clock.Elapsed.TotalSeconds, $process.TotalProcessorTime.TotalSeconds, $peakKb, $process.ExitCode)
# one line ended by a line feed alone: bash reads the fields, and a carriage return would stick to the last
[System.IO.File]::WriteAllText($Result, $line + "`n")
