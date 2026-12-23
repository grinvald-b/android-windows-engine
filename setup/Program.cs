// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
using System;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Windows;

namespace Engine.Setup {
  static class Words {
    public static readonly bool Hebrew = CultureInfo.CurrentUICulture.TwoLetterISOLanguageName == "he"
        || CultureInfo.CurrentCulture.TwoLetterISOLanguageName == "he";
    public static string Get(string hebrew, string english) { return Hebrew ? hebrew : english; }
    public static string Name { get { return Get("הטלפון של Windows", "Phone for Windows"); } }

    public static string Left(double seconds) {
      if (seconds > 86400) return Get("מחשב כמה זמן נשאר", "working out the time");
      if (seconds < 90) return Get("נשארה בערך דקה", "about a minute left");
      return string.Format(Get("נשארו בערך {0} דקות", "about {0} minutes left"), Math.Ceiling(seconds / 60));
    }
  }

  static class Program {
    // Setup.exe [/folder:<folder>] [/uninstall]
    //   /quiet /image:<system.img>  without questions, from an image that is here already: it does
    //                               not download, since only a person can accept Google's terms.
    //   /uninstall /quiet [/all]
    [STAThread] static int Main(string[] words) {
      var choices = new Choices();
      bool quiet = false, uninstall = false, all = false;
      foreach (var word in words) {
        if (word == "/quiet") quiet = true;
        else if (word == "/uninstall") uninstall = true;
        else if (word == "/all") all = true;
        else if (word.StartsWith("/folder:")) choices.Folder = word.Substring(8);
        else if (word.StartsWith("/image:")) choices.Image = word.Substring(7);
      }
      if (!words.Any(w => w.StartsWith("/folder:"))) choices.Folder = Work.InstalledFolder() ?? choices.Folder;
      if (uninstall) {
        // This program is in the folder that it removes, so a copy of it does the work.
        var self = Assembly.GetExecutingAssembly().Location;
        if (string.Equals(Path.GetDirectoryName(self), Path.GetFullPath(choices.Folder).TrimEnd('\\'), StringComparison.OrdinalIgnoreCase)) {
          var copy = Path.Combine(Path.GetTempPath(), "AndroidEngine-remove.exe");
          File.Copy(self, copy, true);
          var other = Process.Start(new ProcessStartInfo(copy, "/uninstall \"/folder:" + choices.Folder + "\"" + (quiet ? " /quiet" : "") + (all ? " /all" : ""))
              { UseShellExecute = false });
          if (!quiet) return 0;
          other.WaitForExit();
          return other.ExitCode;
        }
      }
      if (quiet) {
        string last = null;
        Work.Progress say = (what, part) => {
          if (what != last) Console.WriteLine("{0:HH:mm:ss} {1:0%} {2}", DateTime.Now, part, what);
          last = what;
        };
        try {
          if (uninstall) {
            Work.Uninstall(Path.GetFullPath(choices.Folder).TrimEnd('\\'), all, say);
          } else {
            if (choices.Image == null && !Work.Has(choices.Folder)) {
              Console.WriteLine("/quiet needs /image: only a person can accept Google's terms");
              return 2;
            }
            Work.Install(choices, say, CancellationToken.None);
          }
          return 0;
        } catch (Exception e) {
          Console.WriteLine(e);
          return 1;
        }
      }
      var app = new Application { ShutdownMode = ShutdownMode.OnMainWindowClose };
      return app.Run(new Window1(choices, uninstall));
    }
  }
}
