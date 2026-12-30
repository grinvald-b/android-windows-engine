// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using Microsoft.Win32;
using Microsoft.Win32.SafeHandles;

namespace Engine.Setup {
  /// <summary>A problem with words for the person.</summary>
  sealed class Trouble : Exception {
    public Trouble(string words, Exception inner = null) : base(words, inner) { }
  }

  sealed class Choices {
    public string Folder = DefaultFolder;
    public string Image;                       // a system.img that is here already (for tests)
    public bool Files = true, Desktop = true;  // opens APK files; a sign on the desktop
    public bool Downloads = true;              // apps share the folder for downloads
    public static string DefaultFolder {
      get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), @"Programs\AndroidEngine"); }
    }
  }

  static class Work {
    public const string Version = "0.1";
    const string Source = "https://dl.google.com/android/repository/sys-img/android/";
    const string Archive = "x86_64-37.0_r06.zip", Sha1 = "8842a57a6b146423debb46c1496a9c0986aa1b9e";
    const long ArchiveSize = 907680404, ImageSize = 2528116736, FolderSize = 1350000000;
    const string Revision = "37.0-6";
    /// <summary>What Phone.cs takes out of the image.  An Android folder that was made in another way is made again; what the person keeps stays.</summary>
    const string Form = Revision + " with sounds, contacts and calendars";
    const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\AndroidEngine";
    static readonly string[] Bundles = { ".apks", ".xapk", ".apkm" };

    public delegate void Progress(string what, double part);

    // ---------------------------------------------------------------- the licence
    /// <summary>The terms of Google for its image, from Google's own list.</summary>
    public static string Terms() {
      using (var web = new WebClient { Encoding = Encoding.UTF8 }) {
        var list = web.DownloadString(Source + "sys-img2-5.xml");
        var m = Regex.Match(list, "<license id=\"android-sdk-license\"[^>]*>(.*?)</license>", RegexOptions.Singleline);
        if (!m.Success) throw new InvalidDataException("no licence");
        return WebUtility.HtmlDecode(m.Groups[1].Value).Trim();
      }
    }

    // ---------------------------------------------------------------- installing
    static bool Ready(string folder) {
      var mark = Path.Combine(folder, @"root\google.txt");
      return File.Exists(mark) && File.ReadAllText(mark).Trim() == Form;
    }

    /// <summary>Whether Google's files are here already, so that nothing has to be downloaded.</summary>
    public static bool Has(string folder) { return Ready(folder); }

    public static void Install(Choices choices, Progress say, CancellationToken stop) {
      if (!Environment.Is64BitOperatingSystem || !IsProcessorFeaturePresent(22)) {
        throw new Trouble(Words.Get("המעבד או גרסת Windows ישנים מדי. נדרשים Windows 10 או 11 ומעבד 64 סיביות.",
            "This processor or version of Windows is too old. Windows 10 or 11 on a 64-bit PC is needed."));
      }
      var folder = Path.GetFullPath(choices.Folder);
      Closed(folder);
      Directory.CreateDirectory(folder);
      var root = Path.Combine(folder, "root");
      Finish(root);
      if (!Ready(folder)) {
        long needed = ImageSize + FolderSize + (choices.Image == null ? ArchiveSize : 0) + (200 << 20);
        var disk = new DriveInfo(Path.GetPathRoot(folder));
        if (disk.AvailableFreeSpace < needed) {
          throw new Trouble(string.Format(Words.Get("אין מספיק מקום בכונן {0}. ההתקנה צריכה {1:0.0} GB, ואחריה יישארו בשימוש כ־{2:0.0} GB.",
              "Not enough space on drive {0}. The installation needs {1:0.0} GB, and about {2:0.0} GB stay in use after it."),
              disk.Name, needed / 1e9, FolderSize / 1e9));
        }
        var work = Path.Combine(folder, "download");
        Directory.CreateDirectory(work);
        var image = choices.Image;
        if (image == null) {
          var zip = Path.Combine(work, Archive);
          Download(Source + Archive, zip, say, stop);
          image = Path.Combine(work, "system.img");
          Unpack(zip, image, say, stop);
        }
        Build(image, root, say, stop);
        Remove(work);
      }
      say(Words.Get("מתקין את המנוע", "Installing the engine"), 0.9);
      Own(folder, root);
      Pages(folder, root, say, stop);
      Mounts(root, choices.Downloads);
      Compile(folder, root, say, stop);
      Register(folder, choices);
      say(Words.Get("מוכן", "Ready"), 1);
    }

    static void Download(string url, string to, Progress say, CancellationToken stop) {
      var watch = Stopwatch.StartNew();
      for (int attempt = 0; ; attempt++) {
        try {
          using (var file = new FileStream(to, FileMode.OpenOrCreate, FileAccess.Write, FileShare.None)) {
            if (file.Length > ArchiveSize) file.SetLength(0);
            long at = file.Seek(0, SeekOrigin.End), began = at;
            if (at < ArchiveSize) {
              var ask = (HttpWebRequest)WebRequest.Create(url);
              ask.UserAgent = "AndroidEngine-Setup";
              ask.Timeout = ask.ReadWriteTimeout = 30000;
              if (at > 0) ask.AddRange(at);
              using (var answer = (HttpWebResponse)ask.GetResponse()) {
                if (at > 0 && answer.StatusCode != HttpStatusCode.PartialContent) {
                  file.SetLength(0);
                  at = began = 0;
                }
                if (at + answer.ContentLength != ArchiveSize) throw new Trouble(Words.Get(
                    "ההורדה מ־Google לא התקבלה כראוי. ייתכן שהסינון של האינטרנט חוסם אותה.",
                    "Google's file did not arrive as expected. A filter of the internet may block it."));
                watch.Restart();
                using (var from = answer.GetResponseStream()) {
                  var part = new byte[1 << 17];
                  long told = 0;
                  for (int n; (n = from.Read(part, 0, part.Length)) > 0;) {
                    stop.ThrowIfCancellationRequested();
                    file.Write(part, 0, n);
                    at += n;
                    if (watch.ElapsedMilliseconds - told < 200) continue;
                    told = watch.ElapsedMilliseconds;
                    double speed = (at - began) / Math.Max(0.2, watch.Elapsed.TotalSeconds);
                    say(string.Format(Words.Get("מוריד את אנדרואיד מ־Google · {0} מתוך {1} MB · {2}", "Downloading Android from Google · {0} of {1} MB · {2}"),
                        at >> 20, ArchiveSize >> 20, Words.Left((ArchiveSize - at) / speed)), 0.6 * at / ArchiveSize);
                    attempt = 0;
                  }
                }
              }
            }
          }
          if (new FileInfo(to).Length == ArchiveSize) break;
        } catch (Exception e) when (e is WebException || e is IOException && !(e is FileNotFoundException)) {
          if (Marshal.GetHRForException(e) == unchecked((int)0x80070070)) throw;  // the disk is full
          if (attempt >= 5) throw new Trouble(Words.Get("ההורדה נקטעה. מה שכבר ירד נשמר, ואפשר לנסות שוב.",
              "The download broke off. What has arrived is kept; try again."), e);
        }
        stop.WaitHandle.WaitOne(1000 << Math.Min(attempt, 4));
        stop.ThrowIfCancellationRequested();
      }
      say(Words.Get("בודק שהקובץ הגיע שלם", "Checking that the file is complete"), 0.61);
      using (var file = File.OpenRead(to)) using (var sha = new SHA1Cng()) {
        if (string.Concat(sha.ComputeHash(file).Select(b => b.ToString("x2"))) == Sha1) return;
      }
      File.Delete(to);
      throw new Trouble(Words.Get("הקובץ שהגיע שונה ממה ש־Google פרסמה, ולכן נמחק. כדאי לנסות שוב.",
          "The file is not the one that Google published, so it was deleted. Try again."));
    }

    static void Unpack(string zip, string to, Progress say, CancellationToken stop) {
      using (var archive = ZipFile.OpenRead(zip)) {
        var entry = archive.Entries.First(e => e.FullName.EndsWith("/system.img"));
        using (var from = entry.Open()) using (var file = new FileStream(to, FileMode.Create, FileAccess.Write, FileShare.None, 1)) {
          int none;
          DeviceIoControl(file.SafeFileHandle, 0x900C4, IntPtr.Zero, 0, IntPtr.Zero, 0, out none, IntPtr.Zero);  // sparse
          var part = new byte[1 << 20];
          long at = 0;
          for (;;) {
            int n = 0;
            for (int k; n < part.Length && (k = from.Read(part, n, part.Length - n)) > 0;) n += k;
            if (n == 0) break;
            stop.ThrowIfCancellationRequested();
            if (Array.TrueForAll(part, b => b == 0)) file.Position = at + n; else file.Write(part, 0, n);
            at += n;
            say(Words.Get("פותח את הקבצים", "Unpacking"), 0.62 + 0.12 * at / entry.Length);
          }
          file.SetLength(at);
        }
      }
    }

    static byte[] Part(string name) {
      using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream(name)) using (var m = new MemoryStream()) {
        if (s == null) throw new InvalidOperationException("the setup lacks " + name);
        s.CopyTo(m);
        return m.ToArray();
      }
    }

    static void Build(string image, string root, Progress say, CancellationToken stop) {
      var fresh = root + ".new";
      Remove(fresh);
      long wrote = 0, told = 0;
      var phone = new Phone(fresh, n => {
        wrote += n;
        if (wrote - told < 4 << 20) return;
        told = wrote;
        say(Words.Get("מרכיב את אנדרואיד", "Putting Android together"), 0.74 + 0.15 * Math.Min(1, (double)wrote / FolderSize));
      }, stop);
      using (var file = new FileStream(image, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16)) {
        phone.Make(file, new[] { "android.env", "public.libraries.txt", "ld.config.txt", "engine.prop" }.ToDictionary(n => n, Part));
      }
      // The new one takes the place of the old one by its name.  If something holds a file of the old one, this
      // stops here, and everything is as it was.
      if (Directory.Exists(root)) Directory.Move(@"\\?\" + root, @"\\?\" + root + Old);
      Directory.Move(@"\\?\" + fresh, @"\\?\" + root);
      Finish(root);
      File.WriteAllText(Path.Combine(root, "google.txt"), Form);
    }

    const string Old = ".old";
    /// <summary>What belongs to the person: apps and what they keep stay, also with a new version of Android.</summary>
    static readonly string[] Kept = { "data", "storage" };

    /// <summary>
    /// Takes what apps keep out of the Android that was replaced, and deletes that one only then.  The computer can go
    /// off between any two steps of an update: whoever comes next, also the removal, first goes on from where it stopped.
    /// </summary>
    static void Finish(string root) {
      var old = root + Old;
      if (Directory.Exists(old)) {
        if (!Directory.Exists(root)) {
          Directory.Move(@"\\?\" + old, @"\\?\" + root);
        } else {
          foreach (var kept in Kept) Take(old, root, kept);
          Remove(old);
        }
      }
      // A setup until 0.8.0 put them into the new Android before it had the place of the old one.
      var fresh = root + ".new";
      if (Directory.Exists(root)) {
        foreach (var kept in Kept) if (!Directory.Exists(Path.Combine(root, kept)) || Used(fresh, kept)) Take(fresh, root, kept);
        Remove(fresh);  // (only half made, or nothing of the person is in it any more)
      } else if (Kept.Any(kept => Used(fresh, kept))) {
        Directory.CreateDirectory(root);
        foreach (var kept in Kept) Take(fresh, root, kept);
      }
    }

    /// <summary>Whether a person has something there: apps, what any app keeps (also ours, which nobody installs), or files.</summary>
    static bool Used(string root, string name) {
      var there = @"\\?\" + Path.Combine(root, name);
      if (name != "data") return Directory.Exists(there) && Directory.EnumerateFiles(there, "*", SearchOption.AllDirectories).Any();
      return new[] { @"\app", @"\user\0", @"\user_de\0" }.Any(f => Directory.Exists(there + f) && Directory.EnumerateDirectories(there + f).Any());
    }

    static void Take(string from, string to, string name) {
      if (!Directory.Exists(Path.Combine(from, name))) return;
      // (Somebody opened the phone after an update that was cut off, and began again in the new one: that stays too, beside.)
      if (Used(to, name)) {
        var beside = Path.Combine(Path.GetDirectoryName(to), "saved " + DateTime.Now.ToString("yyyy-MM-dd HH-mm-ss"));
        Directory.CreateDirectory(beside);
        Directory.Move(@"\\?\" + Path.Combine(to, name), @"\\?\" + Path.Combine(beside, name));
      }
      Remove(Path.Combine(to, name));
      Directory.Move(@"\\?\" + Path.Combine(from, name), @"\\?\" + Path.Combine(to, name));
    }

    /// <summary>Our own files, over those of an older version.</summary>
    static void Own(string folder, string root) {
      using (var zip = new ZipArchive(new MemoryStream(Part("engine.zip")), ZipArchiveMode.Read)) {
        foreach (var entry in zip.Entries) {
          if (entry.Name == "") continue;
          var to = Path.GetFullPath(Path.Combine(folder, entry.FullName));
          if (!to.StartsWith(folder + @"\")) throw new InvalidDataException(entry.FullName);
          Directory.CreateDirectory(Path.GetDirectoryName(to));
          entry.ExtractToFile(to, true);
        }
      }
      new Phone(root, n => { }, CancellationToken.None).Configure(Part("engine.prop"));
      var self = Assembly.GetExecutingAssembly().Location;
      var kept = Path.Combine(folder, "Setup.exe");
      if (!string.Equals(self, kept, StringComparison.OrdinalIgnoreCase)) File.Copy(self, kept, true);
    }

    // ---- a newer engine for web pages than the one of Google's image (tools/fetch_webview.sh has the same numbers)
    const string PagesNumber = "782700507", PagesSha256 = "df92842338a5c225feace2fb506381747992643aea8306c27728b055f7d4bf64";
    const string PagesArchive = "https://android.googlesource.com/platform/external/chromium-webview/+archive/" +
        "d623e7b66d22b878a13763e88c9b154bab22438f/149.0.7827.5/x86_64.tar.gz";
    const long PagesSize = 330410968;

    /// <summary>
    /// Apps show pages of the web with this one as soon as it is there.  Without it they have the one of the image, so an
    /// internet that does not give it is no error: the next setup asks again.
    /// </summary>
    static void Pages(string folder, string root, Progress say, CancellationToken stop) {
      var all = Path.Combine(root, @"system\webview");
      var place = Path.Combine(all, PagesNumber);
      var there = new FileInfo(Path.Combine(place, "base.apk"));
      if (!there.Exists || there.Length != PagesSize) {
        if (new DriveInfo(Path.GetPathRoot(folder)).AvailableFreeSpace < PagesSize + (500 << 20)) return;
        var work = Path.Combine(folder, "pages");
        try {
          Remove(work);
          Directory.CreateDirectory(work);
          Fetch(PagesArchive, Path.Combine(work, "base.apk"), say, stop);
          Remove(place);
          Directory.CreateDirectory(all);
          Directory.Move(@"\\?\" + work, @"\\?\" + place);  // (all of it at once)
        } catch (Exception e) when (e is WebException || e is IOException || e is InvalidDataException || e is UnauthorizedAccessException) {
          Remove(work);
          say(Words.Get("מנוע הדפדפן החדש לא ירד, ונשאר זה של Google: ", "The newer browser engine did not arrive, and Google's stays: ") + e.Message, 0.9);
          return;
        }
      }
      foreach (var old in Directory.GetDirectories(all)) if (Path.GetFileName(old) != PagesNumber) Remove(old);
    }

    /// <summary>Whether the internet may give in a moment what it did not give now.  A "no", as that of a filter, stays a "no".</summary>
    static bool Passes(Exception e) {
      var web = e as WebException;
      if (web == null) return e is IOException && Marshal.GetHRForException(e) != unchecked((int)0x80070070);  // (the disk is full)
      var answer = web.Response as HttpWebResponse;
      if (answer != null) return (int)answer.StatusCode >= 500 || (int)answer.StatusCode == 429 || answer.StatusCode == HttpStatusCode.RequestTimeout;
      return web.Status == WebExceptionStatus.Timeout || web.Status == WebExceptionStatus.ReceiveFailure ||
          web.Status == WebExceptionStatus.ConnectionClosed || web.Status == WebExceptionStatus.KeepAliveFailure;
    }

    static void Fetch(string url, string to, Progress say, CancellationToken stop) {
      for (int attempt = 1; ; attempt++) {
        try {
          Take(url, to, say, stop);
          return;
        } catch (Exception e) when (attempt < 4 && Passes(e)) {
          say(Words.Get("מנוע הדפדפן החדש עוד לא ירד, מנסה שוב: ", "The newer browser engine is not here yet, trying again: ") + e.Message, 0.9);
        }
        stop.WaitHandle.WaitOne(1000 << attempt);
        stop.ThrowIfCancellationRequested();
      }
    }

    static void Take(string url, string to, Progress say, CancellationToken stop) {
      var ask = (HttpWebRequest)WebRequest.Create(url);
      ask.UserAgent = "AndroidEngine-Setup";
      ask.Timeout = ask.ReadWriteTimeout = 30000;
      using (var answer = ask.GetResponse()) using (var packed = answer.GetResponseStream())
      using (var from = new GZipStream(packed, CompressionMode.Decompress)) {
        // A tar: for each file a head of 512 bytes, and then what it has, up to the next 512.
        var part = new byte[1 << 17];
        for (;;) {
          if (!Fill(from, part, 512) || part[0] == 0) throw new InvalidDataException(url);
          var name = Encoding.ASCII.GetString(part, 0, 100).TrimEnd('\0');
          long size = Convert.ToInt64(Encoding.ASCII.GetString(part, 124, 11).Trim('\0', ' '), 8);
          bool wanted = name == "webview.apk";
          if (wanted && size != PagesSize) throw new InvalidDataException(name + ": " + size);
          long rest = (size + 511) / 512 * 512, at = 0;
          using (var sha = new SHA256Cng()) using (var file = wanted ? new FileStream(to, FileMode.Create) : Stream.Null) {
            while (rest > 0) {
              stop.ThrowIfCancellationRequested();
              int n = (int)Math.Min(rest, part.Length), real = (int)Math.Min(n, Math.Max(0, size - at));
              if (!Fill(from, part, n)) throw new EndOfStreamException(url);
              if (wanted) {
                sha.TransformBlock(part, 0, real, null, 0);
                file.Write(part, 0, real);
                if (at % (16 << 20) < n) say(Words.Get("מוריד מנוע דפדפן חדש יותר", "Downloading a newer browser engine"), 0.9);
              }
              at += n;
              rest -= n;
            }
            if (!wanted) continue;
            sha.TransformFinalBlock(part, 0, 0);
            if (string.Concat(sha.Hash.Select(b => b.ToString("x2"))) != PagesSha256) throw new InvalidDataException(name + ": SHA-256");
            return;
          }
        }
      }
    }

    static bool Fill(Stream from, byte[] part, int size) {
      for (int at = 0, n; at < size; at += n) if ((n = from.Read(part, at, size - at)) <= 0) return false;
      return true;
    }

    static void Mounts(string root, bool share) {
      var file = Path.Combine(root, "mounts.txt");
      if (!share) {
        File.Delete(file);
        return;
      }
      IntPtr text;
      var id = new Guid("374DE290-123F-4565-9164-39C4925E467B");
      if (SHGetKnownFolderPath(ref id, 0, IntPtr.Zero, out text) != 0) return;
      var downloads = Marshal.PtrToStringUni(text);
      Marshal.FreeCoTaskMem(text);
      File.WriteAllText(file, "/storage/emulated/0/Download\t" + downloads + "\n", new UTF8Encoding(false));
    }

    /// <summary>
    /// Android's own compiler makes machine code of its framework, on this PC and for this PC, so that
    /// apps open faster.  Without it everything works too, so nothing that goes wrong here is an error.
    /// </summary>
    static void Compile(string folder, string root, Progress say, CancellationToken stop) {
      const string Made = Revision + " 1";
      var to = Path.Combine(root, @"data\boot");
      var mark = Path.Combine(to, "made.txt");  // (Android.exe looks for it)
      if (File.Exists(mark) && File.ReadAllText(mark) == Made) return;
      bool good = false;
      try {
        Remove(to);
        Directory.CreateDirectory(Path.Combine(to, "x86_64"));
        var jars = File.ReadAllText(Path.Combine(root, @"system\etc\boot_class_path.txt")).Trim();
        var words = new List<string> {
          root, "/apex/com.android.art/bin/dex2oat64", "--instruction-set=x86_64", "--instruction-set-variant=x86_64",
          "--instruction-set-features=default", "--runtime-arg", "-Xbootclasspath:" + jars, "--runtime-arg", "-Xbootclasspath-locations:" + jars,
          "--runtime-arg", "-Xms64m", "--runtime-arg", "-Xmx512m", "--base=0x70000000", "--image=/data/boot/x86_64/boot.art",
          "--oat-file=/data/boot/x86_64/boot.oat", "--image-format=uncompressed", "--android-root=/system", "--avoid-storing-invocation",
          "--generate-debug-info", "--compiler-filter=speed-profile", "--profile-file=/apex/com.android.art/etc/boot-image.prof",
          "--profile-file=/system/etc/boot-image.prof", "--preloaded-classes=/system/etc/preloaded-classes",
          "--dirty-image-objects=/system/etc/dirty-image-objects",
        };
        foreach (var jar in jars.Split(':')) {
          words.Add("--dex-file=" + jar);
          words.Add("--dex-location=" + jar);
        }
        using (var p = Process.Start(new ProcessStartInfo(Path.Combine(folder, "android-run.exe"),
            string.Join(" ", words.Select(w => "\"" + w + "\""))) { UseShellExecute = false, CreateNoWindow = true, WorkingDirectory = folder })) {
          var watch = Stopwatch.StartNew();
          while (!p.WaitForExit(200)) {
            if (stop.IsCancellationRequested || watch.Elapsed.TotalMinutes > 10) {
              p.Kill();
              p.WaitForExit();
              break;
            }
            say(Words.Get("מתאים את אנדרואיד למחשב הזה", "Fitting Android to this PC"), 0.9 + 0.09 * (1 - Math.Exp(-watch.Elapsed.TotalSeconds / 40)));
          }
          good = p.ExitCode == 0 && File.Exists(Path.Combine(to, @"x86_64\boot.art"));
        }
        if (good) File.WriteAllText(mark, Made);
      } catch (Exception e) when (e is IOException || e is UnauthorizedAccessException || e is System.ComponentModel.Win32Exception) {
        good = false;
      }
      stop.ThrowIfCancellationRequested();
      if (!good) try { Remove(to); } catch (IOException) { }
    }

    // ---------------------------------------------------------------- Windows
    static void Register(string folder, Choices choices) {
      var program = Path.Combine(folder, "Android.exe");
      using (var classes = Registry.CurrentUser.CreateSubKey(@"Software\Classes")) {
        if (choices.Files) {
          using (var k = classes.CreateSubKey(@"AndroidEngine.App")) k.SetValue("", Words.Get("אפליקציית אנדרואיד", "Android app"));
          using (var k = classes.CreateSubKey(@"AndroidEngine.App\DefaultIcon")) k.SetValue("", "\"" + program + "\",0");
          using (var k = classes.CreateSubKey(@"AndroidEngine.App\shell\open\command")) k.SetValue("", "\"" + program + "\" \"%1\"");
          foreach (var kind in new[] { ".apk" }.Concat(Bundles)) {
            using (var k = classes.CreateSubKey(kind + @"\OpenWithProgids")) k.SetValue("AndroidEngine.App", "");
            using (var k = classes.CreateSubKey(kind)) if (k.GetValue("") == null) k.SetValue("", "AndroidEngine.App");
          }
          // Links to apps, as phones know them.
          using (var there = classes.OpenSubKey("market")) if (there == null) {
            using (var k = classes.CreateSubKey("market")) {
              k.SetValue("", "URL:Android");
              k.SetValue("URL Protocol", "");
            }
            using (var k = classes.CreateSubKey(@"market\shell\open\command")) k.SetValue("", "\"" + program + "\" \"%1\"");
          }
        }
      }
      using (var k = Registry.CurrentUser.CreateSubKey(UninstallKey)) {
        k.SetValue("DisplayName", Words.Name);
        k.SetValue("DisplayVersion", Version);
        k.SetValue("DisplayIcon", program);
        k.SetValue("Publisher", "Android Engine for Windows");
        k.SetValue("InstallLocation", folder);
        k.SetValue("UninstallString", "\"" + Path.Combine(folder, "Setup.exe") + "\" /uninstall");
        k.SetValue("URLInfoAbout", "https://github.com/grinvald-b/android-windows-engine");
        k.SetValue("EstimatedSize", (int)(FolderSize >> 10), RegistryValueKind.DWord);
        k.SetValue("NoModify", 1, RegistryValueKind.DWord);
      }
      Shortcut(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), Words.Name + ".lnk"), program, folder);
      if (choices.Desktop) Shortcut(DesktopSign, program, folder);
      SHChangeNotify(0x08000000, 0, IntPtr.Zero, IntPtr.Zero);
    }

    static string DesktopSign {
      get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), Words.Name + ".lnk"); }
    }

    static void Shortcut(string place, string program, string folder) {
      var link = (IShellLink)new ShellLink();
      link.SetPath(program);
      link.SetWorkingDirectory(folder);
      ((System.Runtime.InteropServices.ComTypes.IPersistFile)link).Save(place, true);
    }

    /// <summary>Apps that are open hold the files that change.</summary>
    static void Closed(string folder) {
      // (One whose window was closed a moment ago still saves its data: runtime/window.cc hides it until it ends.)
      for (int i = 0; ; i++) {
        var open = new List<Process>();
        foreach (var process in Process.GetProcessesByName("android-run")) {
          string path;
          try { path = process.MainModule.FileName; } catch (Exception) { continue; }
          if (path.StartsWith(folder + @"\", StringComparison.OrdinalIgnoreCase)) open.Add(process);
        }
        if (open.Count == 0) return;
        if (i == 60 || open.Any(p => p.MainWindowHandle != IntPtr.Zero)) {
          throw new Trouble(Words.Get("יש אפליקציות אנדרואיד פתוחות. צריך לסגור אותן ולנסות שוב.",
              "Android apps are open. Close them and try again."));
        }
        Thread.Sleep(250);
      }
    }

    public static string InstalledFolder() {
      using (var k = Registry.CurrentUser.OpenSubKey(UninstallKey)) return k == null ? null : k.GetValue("InstallLocation") as string;
    }

    /// <summary>Removes everything that Install made, and with `all` also the apps and what they keep.</summary>
    public static void Uninstall(string folder, bool all, Progress say) {
      if (!File.Exists(Path.Combine(folder, "android-run.exe"))) throw new Trouble(Words.Get("התיקייה כבר לא שם.", "The folder is gone."));
      Closed(folder);
      say(Words.Get("מסיר", "Removing"), 0.1);
      Finish(Path.Combine(folder, "root"));
      ForgetBoxes(folder);
      using (var classes = Registry.CurrentUser.CreateSubKey(@"Software\Classes")) {
        classes.DeleteSubKeyTree("AndroidEngine.App", false);
        foreach (var kind in new[] { ".apk" }.Concat(Bundles)) {
          using (var k = classes.OpenSubKey(kind, true)) if (k != null && k.GetValue("") as string == "AndroidEngine.App") k.DeleteValue("");
          using (var k = classes.OpenSubKey(kind + @"\OpenWithProgids", true)) if (k != null) k.DeleteValue("AndroidEngine.App", false);
        }
        using (var k = classes.OpenSubKey(@"market\shell\open\command")) {
          var command = k == null ? null : k.GetValue("") as string;
          if (command != null && command.IndexOf(folder, StringComparison.OrdinalIgnoreCase) >= 0) classes.DeleteSubKeyTree("market", false);
        }
      }
      File.Delete(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), Words.Name + ".lnk"));
      File.Delete(DesktopSign);
      foreach (var one in new[] { "android-run.exe", "Android.exe", "Setup.exe" }) File.Delete(Path.Combine(folder, one));
      foreach (var one in new[] { "angle", "download", "pages", "root.new" }) Remove(Path.Combine(folder, one));
      var root = Path.Combine(folder, "root");
      if (Directory.Exists(root)) {
        foreach (var made in new[] { @"data\boot", @"data\cache" }) Remove(Path.Combine(root, made));
        foreach (var one in Directory.GetDirectories(root)) {
          if (all || !Kept.Contains(Path.GetFileName(one))) Remove(one);
          say(Words.Get("מסיר", "Removing"), 0.5);
        }
        foreach (var one in Directory.GetFiles(root)) File.Delete(one);
        if (all) Remove(root);
      }
      Registry.CurrentUser.DeleteSubKeyTree(UninstallKey, false);
      SHChangeNotify(0x08000000, 0, IntPtr.Zero, IntPtr.Zero);
      if (all && !Directory.EnumerateFileSystemEntries(folder).Any()) Directory.Delete(folder);
    }

    /// <summary>Windows keeps a box (an AppContainer) for each app that was opened.</summary>
    static void ForgetBoxes(string folder) {
      var start = new ProcessStartInfo(Path.Combine(folder, "android-run.exe"), "\"" + Path.Combine(folder, "root") + "\" --forget-boxes") {
        UseShellExecute = false, CreateNoWindow = true
      };
      using (var p = Process.Start(start)) {
        if (!p.WaitForExit(30000)) p.Kill();
      }
    }

    /// <summary>Deletes a folder; never what a link in it leads to.</summary>
    static void Remove(string folder) {
      if (!folder.StartsWith(@"\\?\")) folder = @"\\?\" + folder;
      if (!Directory.Exists(folder)) return;
      if ((File.GetAttributes(folder) & FileAttributes.ReparsePoint) == 0) {
        foreach (var one in Directory.GetDirectories(folder)) Remove(one);
        foreach (var one in Directory.GetFiles(folder)) {
          File.SetAttributes(one, FileAttributes.Normal);
          File.Delete(one);
        }
      }
      Directory.Delete(folder);
    }

    [DllImport("kernel32")] static extern bool IsProcessorFeaturePresent(int feature);
    [DllImport("kernel32")] static extern bool DeviceIoControl(SafeFileHandle h, int code, IntPtr a, int an, IntPtr b, int bn, out int n, IntPtr o);
    [DllImport("shell32")] static extern int SHGetKnownFolderPath(ref Guid id, uint flags, IntPtr token, out IntPtr path);
    [DllImport("shell32")] static extern void SHChangeNotify(int what, uint flags, IntPtr a, IntPtr b);

    [ComImport, Guid("00021401-0000-0000-C000-000000000046")] class ShellLink { }
    [ComImport, Guid("000214F9-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IShellLink {
      void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder file, int size, IntPtr data, uint flags);
      void GetIDList(out IntPtr list);
      void SetIDList(IntPtr list);
      void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder name, int size);
      void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string name);
      void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder folder, int size);
      void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string folder);
      void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder words, int size);
      void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string words);
      void GetHotkey(out short key);
      void SetHotkey(short key);
      void GetShowCmd(out int show);
      void SetShowCmd(int show);
      void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder path, int size, out int icon);
      void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string path, int icon);
      void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string path, uint reserved);
      void Resolve(IntPtr window, uint flags);
      void SetPath([MarshalAs(UnmanagedType.LPWStr)] string file);
    }
  }
}
