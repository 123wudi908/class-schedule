# Tao 事件窗口也具有 WS_VISIBLE。绝不能按枚举顺序向它发送 WM_CLOSE。
if (-not ('PreviewWindow' -as [type])) {
    Add-Type @'
using System;
using System.Runtime.InteropServices;

public static class PreviewWindow {
    [DllImport("user32.dll", CharSet=CharSet.Unicode)]
    static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string cls, string title);
    [DllImport("user32.dll")]
    static extern uint GetWindowThreadProcessId(IntPtr hwnd, out int pid);
    [DllImport("user32.dll")]
    static extern bool IsWindowVisible(IntPtr hwnd);
    [DllImport("user32.dll", SetLastError=true)]
    static extern bool PostMessage(IntPtr hwnd, uint msg, IntPtr w, IntPtr l);

    public static IntPtr Find(int pid) {
        IntPtr h = IntPtr.Zero;
        while ((h = FindWindowEx(IntPtr.Zero, h, "Tauri Window", "课表查询预览版")) != IntPtr.Zero) {
            int owner;
            GetWindowThreadProcessId(h, out owner);
            if (owner == pid && IsWindowVisible(h)) return h;
        }
        return IntPtr.Zero;
    }

    public static bool Close(int pid) {
        IntPtr h = Find(pid);
        return h != IntPtr.Zero && PostMessage(h, 0x10, IntPtr.Zero, IntPtr.Zero);
    }
}
'@
}
