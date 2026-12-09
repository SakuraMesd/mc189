param($exe,$out,$alt,[int]$cx=0,[int]$cy=0)
Add-Type -AssemblyName System.Drawing
Add-Type @"
using System;using System.Runtime.InteropServices;
public class W{[DllImport("user32.dll")]public static extern bool GetWindowRect(IntPtr h,out RECT r);
[DllImport("user32.dll")]public static extern bool SetForegroundWindow(IntPtr h);
[DllImport("user32.dll")]public static extern bool SetCursorPos(int x,int y);
[DllImport("user32.dll")]public static extern void mouse_event(uint f,uint x,uint y,uint d,UIntPtr e);
[DllImport("user32.dll")]public static extern bool SetProcessDPIAware();
public struct RECT{public int L,T,R,B;}}
"@
[W]::SetProcessDPIAware() | Out-Null
$env:LOCALAPPDATA=$alt
$p=Start-Process $exe -PassThru
Start-Sleep 7
$p.Refresh(); $h=$p.MainWindowHandle
[W]::SetForegroundWindow($h) | Out-Null
$r=New-Object W+RECT; [W]::GetWindowRect($h,[ref]$r) | Out-Null
if($cx -gt 0){ [W]::SetCursorPos($r.L+$cx,$r.T+$cy) | Out-Null; Start-Sleep -Milliseconds 300; [W]::mouse_event(2,0,0,0,[UIntPtr]::Zero); [W]::mouse_event(4,0,0,0,[UIntPtr]::Zero); Start-Sleep -Milliseconds 800 }
$w=$r.R-$r.L; $hh=$r.B-$r.T
$b=New-Object System.Drawing.Bitmap $w,$hh
$g=[System.Drawing.Graphics]::FromImage($b); $g.CopyFromScreen($r.L,$r.T,0,0,$b.Size)
$b.Save($out); "$w x $hh"
Stop-Process -Id $p.Id -Force
