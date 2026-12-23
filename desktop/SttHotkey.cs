// Windows half of desktop dictation: global hotkeys, the microphone, an indicator, and pasting.
// Compiled by desktop/install.sh with the .NET Framework csc.exe (C# 5); recognition and cleaning run in WSL.
//
//   SttHotkey.exe <port the WSL worker's socket listens on>
//
// Ctrl+Alt+Space toggles a take; Ctrl+Alt+Shift+Space cancels it.
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Windows.Foundation;
using Windows.Media.Control;

static class Program {
    [STAThread]
    static void Main(string[] args) {
        // SttHotkey.exe --mic-check <seconds> <out.pcm>: record through the same Mic, for diagnosis.
        if (args.Length == 3 && args[0] == "--mic-check") {
            var mic = new Mic();
            mic.Open();
            mic.BeginTake(args[2], chunk => { });
            Thread.Sleep(int.Parse(args[1]) * 1000);
            mic.Close();
            return;
        }
        bool created;
        using (new Mutex(true, "stt_button.SttHotkey", out created)) {
            if (!created) return;
            int port;
            if (args.Length < 1 || !int.TryParse(args[0], out port)) port = 47815;
            Application.EnableVisualStyles();
            Application.Run(new HotkeyWindow(port));
        }
    }
}

class HotkeyWindow : Form {
    [DllImport("user32.dll")] static extern bool RegisterHotKey(IntPtr hWnd, int id, uint modifiers, uint vk);
    [DllImport("user32.dll")] static extern short GetAsyncKeyState(int vk);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint processId);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int count);
    [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint count, INPUT[] inputs, int size);

    [StructLayout(LayoutKind.Sequential)]
    struct INPUT { public uint type; public InputUnion u; }
    // The union must be as large as its largest member, MOUSEINPUT, or SendInput rejects cbSize.
    [StructLayout(LayoutKind.Explicit)]
    struct InputUnion { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
    [StructLayout(LayoutKind.Sequential)]
    struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }
    [StructLayout(LayoutKind.Sequential)]
    struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr dwExtraInfo; }
    const uint INPUT_KEYBOARD = 1, KEYEVENTF_KEYUP = 2;
    const ushort VK_CONTROL = 0x11, VK_MENU = 0x12, VK_SHIFT = 0x10, VK_V = 0x56;

    const int WM_HOTKEY = 0x0312;
    const uint MOD_ALT = 0x1, MOD_CONTROL = 0x2, MOD_SHIFT = 0x4, MOD_NOREPEAT = 0x4000;
    const uint VK_SPACE = 0x20;
    const int TOGGLE = 1, CANCEL = 2;
    const int TAKE_CAP_MS = 300 * 1000;
    const int RESULT_TIMEOUT_MS = 600 * 1000;
    const int START_TRIES = 4;
    const int REFOCUS_MS = 300;
    // Long enough for Claude Code to have collapsed the first paste into its placeholder.
    const int PASTE_AGAIN_MS = 400;
    // Claude Code titles its terminal "<glyph> <topic>", and claude-autoresume swaps the glyph for any session's state
    // (idle, spinner frame, ask, subagents, limit). Braille is left out: it is Grok's spinner.
    const string CLAUDE_TITLE_GLYPHS = "\u2733\u00B7*\u2722\u2736\u273B\u273D\u25D0\u25D1\u2757\u25CB\u29D7";
    // After a take the mic stays open this long, so the next take starts without opening the device.
    const int MIC_WARM_MS = 5 * 60 * 1000;

    readonly int port;
    readonly string takesDir = Path.Combine(Application.StartupPath, "takes");
    readonly string logPath = Path.Combine(Application.StartupPath, "helper.log");
    readonly Indicator indicator = new Indicator();
    readonly Mic mic = new Mic();
    readonly MediaSessions media;
    readonly System.Windows.Forms.Timer capTimer = new System.Windows.Forms.Timer { Interval = TAKE_CAP_MS };
    readonly System.Windows.Forms.Timer micIdleTimer = new System.Windows.Forms.Timer { Interval = MIC_WARM_MS };
    readonly System.Windows.Forms.Timer resultTimeout = new System.Windows.Forms.Timer { Interval = RESULT_TIMEOUT_MS };
    // The connection of the take being recorded or waited on; anything from another one is stale.
    TakeLink link;
    string takePath;
    string waitPath;
    string heardSettled = "", heardPreview = "";
    bool busy;
    IntPtr target;
    DateTime stoppedAt;

    public HotkeyWindow(int port) {
        this.port = port;
        media = new MediaSessions(Log);
        Directory.CreateDirectory(takesDir);
        CreateHandle();
        Claim(TOGGLE, MOD_CONTROL | MOD_ALT, "Ctrl+Alt+Space");
        Claim(CANCEL, MOD_CONTROL | MOD_ALT | MOD_SHIFT, "Ctrl+Alt+Shift+Space");
        capTimer.Tick += (s, e) => { if (takePath != null) Stop(); };
        micIdleTimer.Tick += (s, e) => { micIdleTimer.Stop(); mic.Close(); Log("mic closed after idle"); };
        resultTimeout.Tick += (s, e) => {
            if (waitPath == null) return;
            link.Cancel();
            Finish(TakeLink.ErrorResult("timed out waiting for the transcript"));
        };
    }

    void Claim(int id, uint modifiers, string name) {
        if (RegisterHotKey(Handle, id, modifiers | MOD_NOREPEAT, VK_SPACE)) return;
        Log("hotkey taken by another program: " + name);
        indicator.Flash("\u26A0 " + name + " is taken by another program");
    }

    protected override void SetVisibleCore(bool value) { base.SetVisibleCore(false); }

    protected override void WndProc(ref Message m) {
        if (m.Msg == WM_HOTKEY) {
            if (m.WParam.ToInt32() == TOGGLE) {
                if (takePath == null) Start(); else Stop();
            } else {
                Cancel();
            }
        }
        base.WndProc(ref m);
    }

    void Start() {
        if (busy) return;
        target = GetForegroundWindow();
        micIdleTimer.Stop();
        string id = DateTime.Now.ToString("yyyyMMdd'T'HHmmss") + "-" + Guid.NewGuid().ToString("N").Substring(0, 6);
        string path = Path.Combine(takesDir, id + ".pcm");
        var opened = new TakeLink(port, id, StartSocket, Log,
            (from, heard) => BeginInvoke(new Action(() => Heard(from, heard))),
            (from, result) => BeginInvoke(new Action(() => Landed(from, result))));
        try {
            bool warm = mic.IsOpen;
            mic.Open();
            mic.BeginTake(path, opened.Audio);
            Log("take started warm=" + warm);
        } catch (Exception e) {
            mic.EndTake();
            if (mic.IsOpen) micIdleTimer.Start();
            Log("mic failed: " + e);
            indicator.Flash("⚠ microphone: " + e.Message);
            return;
        }
        takePath = path;
        link = opened;
        heardSettled = heardPreview = "";
        media.PauseAll();
        indicator.ShowText("● Recording");
        capTimer.Start();
        opened.Start();
    }

    void Stop() {
        if (takePath == null) return;
        capTimer.Stop();
        string path = takePath;
        EndRecording();
        takePath = null;
        link.Stop();
        busy = true;
        waitPath = path;
        stoppedAt = DateTime.Now;
        resultTimeout.Start();
        micIdleTimer.Start();
        if (!ShowHeard()) indicator.ShowText("… Transcribing");
    }

    void Cancel() {
        if (waitPath != null) {
            DropLink();
            Delete(waitPath);
            waitPath = null;
            resultTimeout.Stop();
            busy = false;
            indicator.Flash("Cancelled");
            return;
        }
        if (takePath == null) return;
        DropLink();
        capTimer.Stop();
        string path = takePath;
        EndRecording();
        takePath = null;
        Delete(path);
        micIdleTimer.Start();
        indicator.Flash("Cancelled");
    }

    void DropLink() {
        link.Cancel();
        link = null;
    }

    void Delete(string path) {
        try { File.Delete(path); } catch (IOException e) { Log("delete failed: " + e.Message); }
    }

    void Heard(TakeLink from, Dictionary<string, object> heard) {
        if (from != link) return;
        heardSettled = Field(heard, "settled") ?? "";
        heardPreview = Field(heard, "preview") ?? "";
        ShowHeard();
    }

    bool ShowHeard() {
        if (heardSettled.Length + heardPreview.Length == 0) return false;
        bool recording = takePath != null;
        indicator.ShowBubble(recording ? "\u25CF" : "\u2026", recording ? Color.FromArgb(255, 99, 99) : Color.Gray,
            heardSettled, heardPreview);
        return true;
    }

    // Before the stop, a result can only be the worker, or the way to it, failing.
    void Landed(TakeLink from, Dictionary<string, object> result) {
        if (from != link) return;
        if (waitPath != null) Finish(result);
        else FailStart(Field(result, "error") ?? "the worker could not start");
    }

    // A failed start ends the take at once. The pcm stays; the log names it.
    void FailStart(string error) {
        DropLink();
        capTimer.Stop();
        string path = takePath;
        EndRecording();
        takePath = null;
        micIdleTimer.Start();
        Log("start failed: " + error);
        Log("kept recording " + path);
        indicator.Flash("⚠ " + error);
    }

    void Finish(Dictionary<string, object> result) {
        resultTimeout.Stop();
        busy = false;
        string path = waitPath;
        waitPath = null;
        link = null;
        string status = Field(result, "status");
        string text = Field(result, "text");
        Log(string.Format("result status={0} chars={1} stop_to_text_ms={2:0}", status, text == null ? 0 : text.Length,
            (DateTime.Now - stoppedAt).TotalMilliseconds));
        if (status != "text") {
            Log("result error: " + Field(result, "error"));
            Log("kept recording " + path);
            indicator.Flash("⚠ " + (Field(result, "error") ?? status));
            return;
        }
        if (string.IsNullOrEmpty(text)) {
            Delete(path);
            indicator.Flash("No speech heard");
            return;
        }
        indicator.Hide();
        try {
            Paste(text);
            Delete(path);
        } catch (Exception e) {
            Log("paste failed: " + e);
            Log("kept recording " + path);
            indicator.Flash("⚠ paste failed: " + e.Message);
        }
    }

    // Only for a socket that does not answer: WSL is not running, or the socket is not listening.
    // Each launch opens a vmbus channel. That channel's order-7 allocation fails when the VM's memory is
    // fragmented, and wsl.exe then times out at 30 s without the command ever running.
    bool StartSocket(Func<bool> abandoned) {
        for (int attempt = 1; attempt <= START_TRIES && !abandoned(); attempt++) {
            try {
                var info = new ProcessStartInfo("wsl.exe", "-e systemctl --user start stt-dictate.socket") {
                    UseShellExecute = false,
                    CreateNoWindow = true,
                };
                using (var process = Process.Start(info)) {
                    process.WaitForExit();
                    if (process.ExitCode == 0) return true;
                    Log(string.Format("wsl start failed attempt={0}/{1}: exit {2}", attempt, START_TRIES, process.ExitCode));
                }
            } catch (Exception e) {
                Log(string.Format("wsl start failed attempt={0}/{1}: {2}", attempt, START_TRIES, e.Message));
            }
        }
        return false;
    }

    static string Field(Dictionary<string, object> result, string key) {
        object value;
        return result != null && result.TryGetValue(key, out value) && value != null ? value.ToString() : null;
    }

    // Puts the text on the clipboard, and into the window the take was started in if that has focus again.
    void Paste(string text) {
        Clipboard.SetText(text);
        // Sending Ctrl+V while the hotkey's Ctrl/Alt/Shift are still held would type Ctrl+Alt+V.
        while (Held(VK_CONTROL) || Held(VK_MENU) || Held(VK_SHIFT)) Thread.Sleep(20);
        if (!Refocus()) {
            Log("paste withheld target=" + ProcessName(target) + " foreground=" + ProcessName(GetForegroundWindow()));
            indicator.Flash("\u26A0 The window lost focus; the text is on the clipboard");
            return;
        }
        // Windows Terminal here has Ctrl+V unbound, so a plain Ctrl+V reaches Claude Code, which reads the clipboard
        // through two powershell.exe launches; Ctrl+Shift+V is read by the terminal itself, at once.
        bool terminal = ProcessName(target) == "WindowsTerminal";
        string title = terminal ? WindowTitle(target) : "";
        bool again = terminal && IsClaudeCode(title) && ClaudeCollapses(text);
        uint sent = SendChord(terminal);
        Log(string.Format("paste target={0} chord={1} sent={2} claude={3} pastes={4} glyph={5}",
            ProcessName(target), terminal ? "ctrl+shift+v" : "ctrl+v",
            sent == 0 ? "blocked" : "ok", again, again ? 2 : 1,
            title.Length > 0 ? "U+" + ((int)title[0]).ToString("X4") : "-"));
        if (sent == 0) indicator.Flash("\u26A0 Paste was blocked; the text is on the clipboard");
        if (!again) return;
        // A second identical paste expands Claude Code's "[Pasted text]" placeholder in place.
        var second = new System.Windows.Forms.Timer { Interval = PASTE_AGAIN_MS };
        second.Tick += (s, e) => {
            second.Stop();
            second.Dispose();
            bool focused = GetForegroundWindow() == target;
            if (focused) SendChord(true);
            Log("paste again focused=" + focused);
        };
        second.Start();
    }

    // Windows may refuse the switch, and one it grants takes a moment. Keys sent before then go to another window.
    bool Refocus() {
        if (target == IntPtr.Zero) return false;
        if (GetForegroundWindow() != target) SetForegroundWindow(target);
        for (int waited = 0; waited < REFOCUS_MS && GetForegroundWindow() != target; waited += 20) Thread.Sleep(20);
        return GetForegroundWindow() == target;
    }

    // Returns 0 when Windows rejected the input, else the number of events sent.
    static uint SendChord(bool shift) {
        INPUT[] keys = PasteChord(shift);
        // SendInput rather than SendKeys: SendKeys' journal-hook path can drop input on current Windows.
        uint sent = SendInput((uint)keys.Length, keys, Marshal.SizeOf(typeof(INPUT)));
        return sent == keys.Length ? sent : 0;
    }

    static string WindowTitle(IntPtr window) {
        var title = new StringBuilder(256);
        GetWindowText(window, title, title.Capacity);
        return title.ToString();
    }

    static bool IsClaudeCode(string title) {
        return title.Length > 1 && title[1] == ' ' && CLAUDE_TITLE_GLYPHS.IndexOf(title[0]) >= 0;
    }

    // Mirrors Claude Code's own collapse threshold; guessing wrong would paste the text twice.
    static bool ClaudeCollapses(string text) {
        string normal = text.Replace("\r\n", "\n").Replace('\r', '\n');
        int newlines = normal.Length - normal.Replace("\n", "").Length;
        return normal.Length > 800 || newlines > 2;
    }

    static INPUT[] PasteChord(bool shift) {
        var keys = new List<INPUT> { Key(VK_CONTROL, 0) };
        if (shift) keys.Add(Key(VK_SHIFT, 0));
        keys.Add(Key(VK_V, 0));
        keys.Add(Key(VK_V, KEYEVENTF_KEYUP));
        if (shift) keys.Add(Key(VK_SHIFT, KEYEVENTF_KEYUP));
        keys.Add(Key(VK_CONTROL, KEYEVENTF_KEYUP));
        return keys.ToArray();
    }

    static bool Held(ushort vk) { return (GetAsyncKeyState(vk) & 0x8000) != 0; }

    static INPUT Key(ushort vk, uint flags) {
        return new INPUT { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wVk = vk, dwFlags = flags } } };
    }

    static string ProcessName(IntPtr window) {
        try {
            uint pid;
            GetWindowThreadProcessId(window, out pid);
            return Process.GetProcessById((int)pid).ProcessName;
        } catch (Exception) {
            return "?";
        }
    }

    // Media pauses with the take and resumes when the microphone stops, not when the result lands.
    void EndRecording() {
        mic.EndTake();
        media.ResumePaused();
    }

    void Log(string line) {
        try {
            File.AppendAllText(logPath, DateTime.Now.ToString("s") + " " + line + Environment.NewLine);
        } catch (IOException) { }
    }
}

// One take's connection to its WSL worker; stt_button/dictate.py documents the frames. Audio is queued
// from the first sample, so what is spoken while WSL is still being reached is sent once it is.
class TakeLink {
    const int CONNECT_TIMEOUT_MS = 3000;
    // The Windows side of a socket that has only just started listening can lag behind it.
    const int CONNECT_TRIES_AFTER_START = 5;
    const int CONNECT_RETRY_MS = 500;
    const int HEADER_BYTES = 5, MAX_FRAME = 1 << 20;

    readonly int port;
    readonly Func<Func<bool>, bool> startSocket;
    readonly Action<string> log;
    readonly Action<TakeLink, Dictionary<string, object>> heard, landed;
    readonly BlockingCollection<byte[]> outgoing = new BlockingCollection<byte[]>();
    volatile bool cancelled;

    public TakeLink(int port, string id, Func<Func<bool>, bool> startSocket, Action<string> log,
            Action<TakeLink, Dictionary<string, object>> heard, Action<TakeLink, Dictionary<string, object>> landed) {
        this.port = port;
        this.startSocket = startSocket;
        this.log = log;
        this.heard = heard;
        this.landed = landed;
        Queue('H', Encoding.UTF8.GetBytes("{\"id\": \"" + id + "\"}"));
    }

    public static Dictionary<string, object> ErrorResult(string error) {
        return new Dictionary<string, object> { { "status", "error" }, { "error", error } };
    }

    public void Start() { new Thread(Send) { IsBackground = true }.Start(); }

    public void Audio(byte[] chunk) { Queue('A', chunk); }

    public void Stop() { Queue('S', new byte[0]); }

    // Nothing is delivered after a cancel.
    public void Cancel() {
        cancelled = true;
        Queue('C', new byte[0]);
        outgoing.CompleteAdding();
    }

    void Queue(char kind, byte[] payload) {
        var frame = new byte[HEADER_BYTES + payload.Length];
        frame[0] = (byte)kind;
        for (int i = 0; i < 4; i++) frame[1 + i] = (byte)(payload.Length >> (24 - 8 * i));
        Buffer.BlockCopy(payload, 0, frame, HEADER_BYTES, payload.Length);
        try { outgoing.Add(frame); } catch (InvalidOperationException) { }
    }

    void Send() {
        TcpClient client;
        try {
            client = Reach();
        } catch (Exception e) {
            if (!cancelled) landed(this, ErrorResult("WSL did not answer: " + e.Message));
            return;
        }
        using (client) {
            if (cancelled) return;
            NetworkStream stream = client.GetStream();
            var receiver = new Thread(() => Receive(stream)) { IsBackground = true };
            receiver.Start();
            try {
                foreach (byte[] frame in outgoing.GetConsumingEnumerable()) stream.Write(frame, 0, frame.Length);
                // Half-close and let the worker hang up: closing over unread bubbles resets the
                // connection, which can lose the cancel.
                client.Client.Shutdown(SocketShutdown.Send);
            } catch (Exception e) {
                // The receiver reports what became of the take.
                log("send failed: " + e.Message);
            }
            receiver.Join();
        }
    }

    TcpClient Reach() {
        try {
            return Connect();
        } catch (Exception e) {
            log("socket not reachable, starting it through wsl: " + e.Message);
        }
        if (!startSocket(() => cancelled)) throw new IOException("the dictation socket could not be started");
        for (int attempt = 1; ; attempt++) {
            try {
                return Connect();
            } catch (Exception) {
                if (attempt == CONNECT_TRIES_AFTER_START || cancelled) throw;
                Thread.Sleep(CONNECT_RETRY_MS);
            }
        }
    }

    TcpClient Connect() {
        var client = new TcpClient(AddressFamily.InterNetwork);
        try {
            IAsyncResult pending = client.BeginConnect(IPAddress.Loopback, port, null, null);
            if (!pending.AsyncWaitHandle.WaitOne(CONNECT_TIMEOUT_MS)) throw new IOException("connect timed out");
            client.EndConnect(pending);
        } catch (Exception) {
            client.Close();
            throw;
        }
        client.NoDelay = true;
        return client;
    }

    // Ends the sender once the result or the end of the connection has arrived.
    void Receive(NetworkStream stream) {
        Dictionary<string, object> result = null;
        string failure = "WSL closed the connection without a result; see data/dictation/worker.err";
        try {
            var header = new byte[HEADER_BYTES];
            while (result == null && Fill(stream, header)) {
                int length = (header[1] << 24) | (header[2] << 16) | (header[3] << 8) | header[4];
                if (length < 0 || length > MAX_FRAME) throw new IOException("frame of " + length + " bytes");
                var payload = new byte[length];
                if (!Fill(stream, payload)) break;
                var message = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(Encoding.UTF8.GetString(payload));
                if (header[0] == 'R') result = message;
                else if (header[0] == 'B' && !cancelled) heard(this, message);
            }
        } catch (Exception e) {
            failure = e.Message;
        }
        if (!cancelled) landed(this, result ?? ErrorResult(failure));
        outgoing.CompleteAdding();
    }

    static bool Fill(Stream stream, byte[] buffer) {
        for (int got = 0; got < buffer.Length; ) {
            int read = stream.Read(buffer, got, buffer.Length - got);
            if (read == 0) return false;
            got += read;
        }
        return true;
    }
}

// Small always-on-top label that never takes focus from the app being dictated into.
class Indicator : Form {
    const int WS_EX_TOPMOST = 0x8, WS_EX_TRANSPARENT = 0x20, WS_EX_TOOLWINDOW = 0x80, WS_EX_NOACTIVATE = 0x08000000;
    readonly Label label = new Label();
    readonly BubbleView view = new BubbleView { Visible = false };
    readonly System.Windows.Forms.Timer hideTimer = new System.Windows.Forms.Timer { Interval = 2500 };

    public Indicator() {
        FormBorderStyle = FormBorderStyle.None;
        ShowInTaskbar = false;
        TopMost = true;
        BackColor = Color.FromArgb(32, 32, 32);
        Opacity = 0.9;
        label.ForeColor = Color.White;
        label.Font = new Font("Segoe UI", 11f);
        label.AutoSize = true;
        label.Padding = new Padding(12, 6, 12, 6);
        Controls.Add(label);
        Controls.Add(view);
        AutoSize = true;
        AutoSizeMode = AutoSizeMode.GrowAndShrink;
        hideTimer.Tick += (s, e) => { hideTimer.Stop(); Hide(); };
    }

    protected override bool ShowWithoutActivation { get { return true; } }

    protected override CreateParams CreateParams {
        get {
            CreateParams p = base.CreateParams;
            p.ExStyle |= WS_EX_TOPMOST | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE;
            return p;
        }
    }

    public void ShowText(string text) {
        hideTimer.Stop();
        view.Visible = false;
        label.Visible = true;
        AutoSize = true;
        label.Text = text;
        Show();
        Place();
    }

    // Up to four lines of what has been heard: settled text in white, the streaming preview gray.
    public void ShowBubble(string status, Color statusColor, string settled, string preview) {
        hideTimer.Stop();
        Size size = view.Compose(status, statusColor, settled, preview);
        label.Visible = false;
        AutoSize = false;
        view.Visible = true;
        view.Size = size;
        ClientSize = size;
        Show();
        Place();
    }

    void Place() {
        Rectangle area = Screen.PrimaryScreen.WorkingArea;
        Location = new Point(area.Left + (area.Width - Width) / 2, area.Bottom - Height - 24);
    }

    public void Flash(string text) {
        ShowText(text);
        hideTimer.Start();
    }
}

class BubbleView : Control {
    const int MAX_WIDTH = 640, MAX_LINES = 4, PAD_X = 12, PAD_Y = 8;
    static readonly Font font = new Font("Segoe UI", 11f);
    static readonly Color Settled = Color.White, Preview = Color.FromArgb(150, 150, 150);
    struct Piece { public string Text; public Color Color; public int X; }
    List<List<Piece>> lines = new List<List<Piece>>();
    int lineHeight;

    public BubbleView() {
        DoubleBuffered = true;
        BackColor = Color.FromArgb(32, 32, 32);
    }

    static int Measure(string text) {
        return TextRenderer.MeasureText(text, font, new Size(int.MaxValue, 0), TextFormatFlags.NoPadding).Width;
    }

    // Flows the words into lines of at most MAX_WIDTH, keeps the last MAX_LINES, and returns the size they need.
    public Size Compose(string status, Color statusColor, string settled, string preview) {
        var words = new List<KeyValuePair<string, Color>> { new KeyValuePair<string, Color>(status, statusColor) };
        foreach (string word in settled.Replace("\r", "").Replace("\n", " \n ").Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries))
            words.Add(new KeyValuePair<string, Color>(word, Settled));
        foreach (string word in preview.Split(new[] { ' ' }, StringSplitOptions.RemoveEmptyEntries))
            words.Add(new KeyValuePair<string, Color>(word, Preview));

        int space = Measure("a a") - 2 * Measure("a");
        lineHeight = TextRenderer.MeasureText("Ag", font, new Size(int.MaxValue, 0), TextFormatFlags.NoPadding).Height;
        var flowed = new List<List<Piece>> { new List<Piece>() };
        int x = 0, widest = 0;
        foreach (var word in words) {
            if (word.Key == "\n") {
                if (flowed[flowed.Count - 1].Count > 0) { flowed.Add(new List<Piece>()); x = 0; }
                continue;
            }
            int width = Measure(word.Key);
            if (x > 0 && x + space + width > MAX_WIDTH - 2 * PAD_X) { flowed.Add(new List<Piece>()); x = 0; }
            if (x > 0) x += space;
            flowed[flowed.Count - 1].Add(new Piece { Text = word.Key, Color = word.Value, X = x });
            x += width;
            widest = Math.Max(widest, x);
        }
        if (flowed.Count > MAX_LINES) flowed = flowed.GetRange(flowed.Count - MAX_LINES, MAX_LINES);
        lines = flowed;
        Invalidate();
        return new Size(Math.Max(widest, 120) + 2 * PAD_X, lines.Count * lineHeight + 2 * PAD_Y);
    }

    protected override void OnPaint(PaintEventArgs e) {
        for (int i = 0; i < lines.Count; i++)
            foreach (Piece piece in lines[i])
                TextRenderer.DrawText(e.Graphics, piece.Text, font, new Point(PAD_X + piece.X, PAD_Y + i * lineHeight),
                    piece.Color, TextFormatFlags.NoPadding);
    }
}

// The microphone through the waveIn API, which delivers 16 kHz mono PCM16 through Windows' own
// resampler. It stays open between takes while warm; audio outside a take only feeds the pre-roll.
class Mic {
    [DllImport("winmm.dll")] static extern int waveInOpen(out IntPtr handle, uint device, ref WAVEFORMATEX format, IntPtr callback, IntPtr instance, uint flags);
    [DllImport("winmm.dll")] static extern int waveInPrepareHeader(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] static extern int waveInUnprepareHeader(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] static extern int waveInAddBuffer(IntPtr handle, IntPtr header, int size);
    [DllImport("winmm.dll")] static extern int waveInStart(IntPtr handle);
    [DllImport("winmm.dll")] static extern int waveInReset(IntPtr handle);
    [DllImport("winmm.dll")] static extern int waveInClose(IntPtr handle);

    [StructLayout(LayoutKind.Sequential)]
    struct WAVEFORMATEX { public ushort wFormatTag, nChannels; public uint nSamplesPerSec, nAvgBytesPerSec; public ushort nBlockAlign, wBitsPerSample, cbSize; }
    [StructLayout(LayoutKind.Sequential)]
    struct WAVEHDR { public IntPtr lpData; public uint dwBufferLength, dwBytesRecorded; public IntPtr dwUser; public uint dwFlags, dwLoops; public IntPtr lpNext, reserved; }

    const uint WAVE_MAPPER = 0xFFFFFFFF, WHDR_DONE = 1, CALLBACK_EVENT = 0x50000;
    const int BYTES_PER_SECOND = 32000, BUFFER_BYTES = 1600, BUFFERS = 16;
    // Audio kept from just before the hotkey, so a first word spoken with the keypress is not clipped.
    const int PRE_ROLL_BYTES = BYTES_PER_SECOND * 3 / 10;

    readonly object sync = new object();
    readonly Queue<byte[]> preRoll = new Queue<byte[]>();
    int preRollBytes;
    IntPtr handle = IntPtr.Zero;
    IntPtr[] headers;
    Thread drainer;
    volatile bool running;
    // Set by the device each time it finishes a buffer.
    readonly AutoResetEvent filled = new AutoResetEvent(false);
    FileStream take;
    Action<byte[]> send;

    public bool IsOpen { get { return handle != IntPtr.Zero; } }

    public void Open() {
        if (IsOpen) return;
        var format = new WAVEFORMATEX { wFormatTag = 1, nChannels = 1, nSamplesPerSec = 16000, nAvgBytesPerSec = BYTES_PER_SECOND, nBlockAlign = 2, wBitsPerSample = 16 };
        int error = waveInOpen(out handle, WAVE_MAPPER, ref format, filled.SafeWaitHandle.DangerousGetHandle(), IntPtr.Zero, CALLBACK_EVENT);
        if (error != 0) { handle = IntPtr.Zero; throw new IOException("waveInOpen failed with MMRESULT " + error); }
        headers = new IntPtr[BUFFERS];
        int size = Marshal.SizeOf(typeof(WAVEHDR));
        for (int i = 0; i < BUFFERS; i++) {
            var header = new WAVEHDR { lpData = Marshal.AllocHGlobal(BUFFER_BYTES), dwBufferLength = BUFFER_BYTES };
            headers[i] = Marshal.AllocHGlobal(size);
            Marshal.StructureToPtr(header, headers[i], false);
            waveInPrepareHeader(handle, headers[i], size);
            waveInAddBuffer(handle, headers[i], size);
        }
        waveInStart(handle);
        running = true;
        drainer = new Thread(Drain) { IsBackground = true };
        drainer.Start();
    }

    // The take goes to the file, which a failed take is recovered from, and to send.
    public void BeginTake(string path, Action<byte[]> send) {
        lock (sync) {
            take = new FileStream(path, FileMode.Create, FileAccess.Write, FileShare.ReadWrite | FileShare.Delete);
            this.send = send;
            foreach (byte[] chunk in preRoll) Record(chunk);
        }
    }

    void Record(byte[] chunk) {
        send(chunk);
        if (take == null) return;
        try {
            take.Write(chunk, 0, chunk.Length);
            take.Flush();
        } catch (IOException) {
            // A full disk loses the copy a failed take is recovered from, not the take.
            CloseFile();
        }
    }

    public void EndTake() {
        lock (sync) {
            CloseFile();
            send = null;
        }
    }

    void CloseFile() {
        FileStream file = take;
        take = null;
        try { if (file != null) file.Dispose(); } catch (IOException) { }
    }

    public void Close() {
        if (!IsOpen) return;
        EndTake();
        running = false;
        filled.Set();
        drainer.Join();
        waveInReset(handle);
        int size = Marshal.SizeOf(typeof(WAVEHDR));
        foreach (IntPtr header in headers) {
            waveInUnprepareHeader(handle, header, size);
            Marshal.FreeHGlobal(((WAVEHDR)Marshal.PtrToStructure(header, typeof(WAVEHDR))).lpData);
            Marshal.FreeHGlobal(header);
        }
        waveInClose(handle);
        handle = IntPtr.Zero;
        lock (sync) { preRoll.Clear(); preRollBytes = 0; }
    }

    // Buffers fill in the order they were queued, so they are drained in that same order.
    void Drain() {
        int size = Marshal.SizeOf(typeof(WAVEHDR));
        int next = 0;
        while (running) {
            IntPtr header = headers[next];
            var h = (WAVEHDR)Marshal.PtrToStructure(header, typeof(WAVEHDR));
            if ((h.dwFlags & WHDR_DONE) == 0) {
                filled.WaitOne();
                continue;
            }
            var chunk = new byte[h.dwBytesRecorded];
            Marshal.Copy(h.lpData, chunk, 0, chunk.Length);
            Consume(chunk);
            waveInUnprepareHeader(handle, header, size);
            h.dwFlags = 0;
            h.dwBytesRecorded = 0;
            Marshal.StructureToPtr(h, header, false);
            waveInPrepareHeader(handle, header, size);
            waveInAddBuffer(handle, header, size);
            next = (next + 1) % BUFFERS;
        }
    }

    void Consume(byte[] chunk) {
        lock (sync) {
            if (send != null) Record(chunk);
            preRoll.Enqueue(chunk);
            preRollBytes += chunk.Length;
            while (preRollBytes - preRoll.Peek().Length >= PRE_ROLL_BYTES) preRollBytes -= preRoll.Dequeue().Length;
        }
    }
}

// Pauses the media sessions that are playing when a take starts and resumes exactly those when it ends.
// Calls are chained on one task so a quick stop cannot resume before the pause has run.
class MediaSessions {
    readonly Action<string> log;
    readonly object sync = new object();
    readonly List<GlobalSystemMediaTransportControlsSession> paused = new List<GlobalSystemMediaTransportControlsSession>();
    Task last = Task.FromResult(0);

    public MediaSessions(Action<string> log) { this.log = log; }

    public void PauseAll() { Enqueue(Pause); }

    public void ResumePaused() { Enqueue(Resume); }

    void Enqueue(Action work) {
        lock (sync) {
            last = last.ContinueWith(t => {
                try { work(); } catch (Exception e) { log("media: " + e.Message); }
            });
        }
    }

    // The framework's AsTask() needs the SDK's Windows.winmd, which csc here does not have, so the operation is polled.
    static T Await<T>(IAsyncOperation<T> operation) {
        while (operation.Status == AsyncStatus.Started) Thread.Sleep(10);
        if (operation.Status != AsyncStatus.Completed) throw new InvalidOperationException("media request " + operation.Status);
        return operation.GetResults();
    }

    void Pause() {
        var manager = Await(GlobalSystemMediaTransportControlsSessionManager.RequestAsync());
        foreach (var session in manager.GetSessions()) {
            if (session.GetPlaybackInfo().PlaybackStatus != GlobalSystemMediaTransportControlsSessionPlaybackStatus.Playing) continue;
            if (Await(session.TryPauseAsync())) paused.Add(session);
        }
        log("media paused=" + paused.Count);
    }

    void Resume() {
        int resumed = 0;
        foreach (var session in paused) {
            try { if (Await(session.TryPlayAsync())) resumed++; } catch (Exception e) { log("media: " + e.Message); }
        }
        if (paused.Count > 0) log("media resumed=" + resumed);
        paused.Clear();
    }
}
