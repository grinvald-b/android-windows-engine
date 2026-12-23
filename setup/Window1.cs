// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using Microsoft.Win32;
using Path = System.IO.Path;

namespace Engine.Setup {
  sealed class Window1 : Window {
    readonly Choices _choices;
    readonly bool _dark, _remove;
    readonly Grid _page = new Grid { Margin = new Thickness(36, 30, 36, 28) };
    readonly Brush _text, _soft, _card, _accent, _line, _back;
    CancellationTokenSource _stop;
    bool _busy;

    static Brush Paint(uint rgb) {
      var b = new SolidColorBrush(Color.FromRgb((byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb));
      b.Freeze();
      return b;
    }

    public Window1(Choices choices, bool remove) {
      _choices = choices;
      _remove = remove;
      using (var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize")) {
        _dark = k != null && k.GetValue("AppsUseLightTheme") is int && (int)k.GetValue("AppsUseLightTheme") == 0;
      }
      _back = Paint(_dark ? 0x15141Bu : 0xF6F5FB);
      _card = Paint(_dark ? 0x211F2Au : 0xFFFFFF);
      _text = Paint(_dark ? 0xF1EFF8u : 0x1B1A23);
      _soft = Paint(_dark ? 0xA9A6B8u : 0x686676);
      _accent = Paint(_dark ? 0xA79BFFu : 0x5546D6);
      _line = Paint(_dark ? 0x35323Fu : 0xE6E4EF);
      Title = Words.Name;
      Width = 860;
      Height = 580;
      ResizeMode = ResizeMode.CanMinimize;
      WindowStartupLocation = WindowStartupLocation.CenterScreen;
      FlowDirection = Words.Hebrew ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
      FontFamily = new FontFamily("Segoe UI Variable Text, Segoe UI");
      FontSize = 14.5;
      Background = _back;
      Foreground = _text;
      UseLayoutRounding = true;
      using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("icon.png")) {
        Icon = BitmapFrame.Create(s, BitmapCreateOptions.None, BitmapCacheOption.OnLoad);
      }
      SourceInitialized += (o, e) => {
        int dark = _dark ? 1 : 0;
        DwmSetWindowAttribute(new WindowInteropHelper(this).Handle, 20, ref dark, 4);
      };
      Closing += (o, e) => {
        if (!_busy) return;
        e.Cancel = true;
        if (_stop != null && Ask(Words.Get("לעצור את ההתקנה? מה שכבר ירד יישמר.", "Stop the installation? What has arrived is kept."))) _stop.Cancel();
      };
      var all = new Grid();
      all.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(280) });
      all.ColumnDefinitions.Add(new ColumnDefinition());
      all.Children.Add(Side());
      Grid.SetColumn(_page, 1);
      all.Children.Add(_page);
      Content = all;
      if (_remove) RemovePage(); else WelcomePage();
    }

    // ---------------------------------------------------------------- pieces
    UIElement Side() {
      var side = new Grid { Background = new LinearGradientBrush(Color.FromRgb(0x4A, 0x3B, 0xCF), Color.FromRgb(0xF0, 0x70, 0x9F), new Point(0, 0), new Point(1, 1)) };
      var phone = new Border {
        Width = 150, Height = 268, CornerRadius = new CornerRadius(26), BorderThickness = new Thickness(5), BorderBrush = Paint(0x17151F),
        Background = new LinearGradientBrush(Color.FromRgb(0x2E, 0x2A, 0x5E), Color.FromRgb(0x7A, 0x4F, 0xB8), new Point(0, 0), new Point(0.6, 1)),
        Effect = new DropShadowEffect { BlurRadius = 34, ShadowDepth = 10, Opacity = 0.35, Direction = 270 },
        VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 0, 0, 56),
        RenderTransformOrigin = new Point(0.5, 0.5), RenderTransform = new RotateTransform(-5),
      };
      var tiles = new UniformGrid { Columns = 3, Rows = 4, Margin = new Thickness(12, 62, 12, 14) };
      uint[] colours = { 0xFF7A59, 0x35C28B, 0x4C8DFF, 0xFFC247, 0xB06BFF, 0x20B5C9, 0xFF5C8A, 0x7ED957, 0x8C9BFF, 0xFF9F43, 0x2BD4B4, 0xE36BFF };
      foreach (var c in colours) tiles.Children.Add(new Border { Width = 27, Height = 27, CornerRadius = new CornerRadius(8.5), Background = Paint(c) });
      var screen = new Grid();
      screen.Children.Add(new TextBlock { Text = DateTime.Now.ToString("H:mm"), FontSize = 25, FontWeight = FontWeights.Light, Foreground = Brushes.White,
          HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 20, 0, 0), FlowDirection = FlowDirection.LeftToRight });
      screen.Children.Add(tiles);
      phone.Child = screen;
      side.Children.Add(phone);
      side.Children.Add(new TextBlock { Text = Words.Name, FontSize = 20, FontWeight = FontWeights.SemiBold, Foreground = Brushes.White, TextAlignment = TextAlignment.Center,
          VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(16, 0, 16, 54) });
      side.Children.Add(new TextBlock { Text = Words.Get("אפליקציות אנדרואיד, כחלונות רגילים", "Android apps, in windows of their own"), FontSize = 13, Foreground = Paint(0xF4EEFF),
          TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(16, 0, 16, 28) });
      return side;
    }

    TextBlock Say(string words, double size, Brush colour, bool strong = false) {
      return new TextBlock { Text = words, FontSize = size, Foreground = colour, TextWrapping = TextWrapping.Wrap,
                             FontWeight = strong ? FontWeights.SemiBold : FontWeights.Normal, LineHeight = size * 1.42 };
    }

    Button Press(string words, bool strong, Action click) {
      var shape = new FrameworkElementFactory(typeof(Border), "shape");
      shape.SetValue(Border.CornerRadiusProperty, new CornerRadius(12));
      shape.SetValue(Border.BackgroundProperty, new TemplateBindingExtension(BackgroundProperty));
      shape.SetValue(Border.BorderBrushProperty, new TemplateBindingExtension(BorderBrushProperty));
      shape.SetValue(Border.BorderThicknessProperty, new TemplateBindingExtension(BorderThicknessProperty));
      var inside = new FrameworkElementFactory(typeof(ContentPresenter));
      inside.SetValue(HorizontalAlignmentProperty, HorizontalAlignment.Center);
      inside.SetValue(VerticalAlignmentProperty, VerticalAlignment.Center);
      inside.SetValue(MarginProperty, new Thickness(24, 10, 24, 11));
      shape.AppendChild(inside);
      var look = new ControlTemplate(typeof(Button)) { VisualTree = shape };
      Action<DependencyProperty, object, double> when = (what, value, opacity) => {
        var t = new Trigger { Property = what, Value = value };
        t.Setters.Add(new Setter(OpacityProperty, opacity));
        look.Triggers.Add(t);
      };
      when(IsMouseOverProperty, true, 0.88);
      when(ButtonBase.IsPressedProperty, true, 0.74);
      when(IsEnabledProperty, false, 0.4);
      var b = new Button { Content = words, Template = look, FontWeight = FontWeights.SemiBold, Cursor = Cursors.Hand, MinWidth = 120, IsDefault = strong,
                           Background = strong ? _accent : Brushes.Transparent, Foreground = strong ? (_dark ? Paint(0x15141B) : Brushes.White) : _accent,
                           BorderBrush = _line, BorderThickness = new Thickness(strong ? 0 : 1.5) };
      b.Click += (o, e) => click();
      return b;
    }

    CheckBox Tick(string words, bool on, Action<bool> changed) {
      var c = new CheckBox { Content = Say(words, 14, _text), IsChecked = on, VerticalContentAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 5, 0, 5), Cursor = Cursors.Hand };
      AutomationProperties.SetName(c, words);
      c.Click += (o, e) => changed(c.IsChecked == true);
      return c;
    }

    /// <summary>A page: a title, what is in the middle, and buttons below.</summary>
    void Page(string title, UIElement middle, params Button[] buttons) {
      _page.Children.Clear();
      _page.RowDefinitions.Clear();
      foreach (var h in new[] { GridLength.Auto, new GridLength(1, GridUnitType.Star), GridLength.Auto }) _page.RowDefinitions.Add(new RowDefinition { Height = h });
      var top = Say(title, 25, _text, true);
      top.Margin = new Thickness(0, 0, 0, 14);
      AutomationProperties.SetHeadingLevel(top, AutomationHeadingLevel.Level1);
      _page.Children.Add(top);
      Grid.SetRow(middle, 1);
      _page.Children.Add(middle);
      var row = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 18, 0, 0) };
      foreach (var b in buttons) {
        b.Margin = new Thickness(0, 0, 12, 0);
        row.Children.Add(b);
      }
      Grid.SetRow(row, 2);
      _page.Children.Add(row);
      _page.BeginAnimation(OpacityProperty, new DoubleAnimation(0, 1, TimeSpan.FromMilliseconds(180)));
    }

    bool Ask(string words) {
      return MessageBox.Show(this, words, Title, MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No,
          Words.Hebrew ? MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign : 0) == MessageBoxResult.Yes;
    }

    Border Card(UIElement inside, double pad = 16) {
      return new Border { Background = _card, CornerRadius = new CornerRadius(16), Padding = new Thickness(pad), Child = inside, BorderBrush = _line, BorderThickness = new Thickness(1) };
    }

    // ---------------------------------------------------------------- pages
    void WelcomePage() {
      bool here = Work.Has(_choices.Folder);
      var column = new StackPanel();
      column.Children.Add(Say(here
          ? Words.Get("אנדרואיד כבר נמצא במחשב. העדכון מחליף רק את המנוע, והאפליקציות והנתונים שלהן נשארים.", "Android is on this computer already. The update replaces only the engine; apps and their data stay.")
          : Words.Get("ההתקנה מורידה את אנדרואיד 17 ישירות מ־Google (כ־870 MB) ומרכיבה אותו במחשב. אין צורך בהרשאות מנהל או במכונה וירטואלית.",
                      "The setup downloads Android 17 directly from Google (about 870 MB) and puts it together on this computer. It needs no administrator and no virtual machine."), 14.5, _soft));
      var ticks = new StackPanel();
      ticks.Children.Add(Tick(Words.Get("לפתוח קובצי APK בלחיצה כפולה", "Open APK files with a double click"), _choices.Files, v => _choices.Files = v));
      ticks.Children.Add(Tick(Words.Get("אפליקציות שיקבלו הרשאה יראו את תיקיית ההורדות של Windows", "Apps that get permission see the Downloads folder of Windows"), _choices.Downloads, v => _choices.Downloads = v));
      ticks.Children.Add(Tick(Words.Get("סמל על שולחן העבודה", "A sign on the desktop"), _choices.Desktop, v => _choices.Desktop = v));
      var card = Card(ticks);
      card.Margin = new Thickness(0, 18, 0, 0);
      column.Children.Add(card);
      var place = new DockPanel { Margin = new Thickness(4, 16, 4, 0) };
      var words = Say("\u2066" + _choices.Folder + "\u2069", 12.5, _soft);
      words.TextTrimming = TextTrimming.CharacterEllipsis;
      words.TextWrapping = TextWrapping.NoWrap;
      words.VerticalAlignment = VerticalAlignment.Center;
      if (!here) {
        var change = Press(Words.Get("מקום אחר", "Change"), false, () => {
          using (var d = new System.Windows.Forms.FolderBrowserDialog { Description = Words.Get("איפה להתקין?", "Where to install?") }) {
            if (d.ShowDialog() != System.Windows.Forms.DialogResult.OK) return;
            _choices.Folder = Path.Combine(d.SelectedPath, "AndroidEngine");
            words.Text = "\u2066" + _choices.Folder + "\u2069";
          }
        });
        DockPanel.SetDock(change, Dock.Right);
        place.Children.Add(change);
      }
      place.Children.Add(words);
      column.Children.Add(place);
      Page(here ? Words.Get("עדכון", "Update") : Words.Get("טלפון אנדרואיד בתוך Windows", "An Android phone inside Windows"), column,
          Press(here ? Words.Get("עדכון", "Update") : Words.Get("המשך", "Next"), true, () => { if (here) Begin(); else TermsPage(); }));
    }

    async void TermsPage() {
      Page(Words.Get("הרישיון של Google", "Google's terms"), Say(Words.Get("טוען את הרישיון…", "Loading the terms…"), 14.5, _soft),
          Press(Words.Get("חזרה", "Back"), false, WelcomePage));
      string terms;
      try {
        terms = await Task.Run(() => Work.Terms());
      } catch (Exception) {
        Page(Words.Get("אין חיבור ל־Google", "No connection to Google"), Say(Words.Get(
            "לא הצלחתי לקבל את הרישיון מ־dl.google.com. כדאי לבדוק את החיבור לאינטרנט, ושהסינון שמותקן במחשב מאפשר את הכתובת הזאת.",
            "The terms could not be loaded from dl.google.com. Check the connection, and that a filter on this computer allows that address."), 14.5, _soft),
            Press(Words.Get("ניסיון נוסף", "Try again"), true, TermsPage), Press(Words.Get("חזרה", "Back"), false, WelcomePage));
        return;
      }
      var column = new DockPanel();
      var note = Say(Words.Get("אנדרואיד מגיע מ־Google, ולכן נדרשת הסכמה לתנאים שלה (באנגלית).", "Android comes from Google, so its terms have to be accepted."), 14, _soft);
      note.Margin = new Thickness(0, 0, 0, 10);
      DockPanel.SetDock(note, Dock.Top);
      column.Children.Add(note);
      Button go = null;
      go = Press(Words.Get("התקנה", "Install"), true, Begin);
      go.IsEnabled = false;
      var agree = Tick(Words.Get("קראתי את התנאים ואני מסכים או מסכימה להם", "I have read the terms and I agree to them"), false, v => go.IsEnabled = v);
      agree.Margin = new Thickness(2, 12, 0, 0);
      DockPanel.SetDock(agree, Dock.Bottom);
      column.Children.Add(agree);
      column.Children.Add(Card(new TextBox { Text = terms, IsReadOnly = true, TextWrapping = TextWrapping.Wrap, BorderThickness = new Thickness(0), Background = Brushes.Transparent,
          Foreground = _text, FlowDirection = FlowDirection.LeftToRight, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, FontSize = 12.5 }, 10));
      Page(Words.Get("הרישיון של Google", "Google's terms"), column, go, Press(Words.Get("חזרה", "Back"), false, WelcomePage));
    }

    void Begin() {
      Run(Words.Get("מתקין", "Installing"), (say, stop) => Work.Install(_choices, say, stop), () => {
        var folder = Path.GetFullPath(_choices.Folder);
        Page(Words.Get("הטלפון מוכן", "The phone is ready"), Say(Words.Get(
            "יש בו חנות עם אלפי אפליקציות חופשיות, ואפשר גם לפתוח כל קובץ APK בלחיצה כפולה.\n\nהפתיחה הראשונה איטית מעט יותר מהבאות.",
            "It has a store with thousands of free apps, and any APK file opens with a double click.\n\nThe first start takes a little longer than the next ones."), 14.5, _soft),
            Press(Words.Get("פתיחה", "Open"), true, () => {
              Process.Start(new ProcessStartInfo(Path.Combine(folder, "Android.exe")) { WorkingDirectory = folder, UseShellExecute = false });
              Close();
            }), Press(Words.Get("סגירה", "Close"), false, Close));
      }, WelcomePage);
    }

    void RemovePage() {
      bool all = false;
      var column = new StackPanel();
      column.Children.Add(Say(Words.Get("המנוע, אנדרואיד והקיצורים יוסרו מהמחשב.", "The engine, Android and the shortcuts will be removed from this computer."), 14.5, _soft));
      var card = Card(Tick(Words.Get("למחוק גם את האפליקציות, החשבונות והקבצים שבתוכן", "Also delete the apps, with their accounts and files"), false, v => all = v));
      card.Margin = new Thickness(0, 18, 0, 0);
      column.Children.Add(card);
      Page(Words.Get("הסרה", "Remove"), column, Press(Words.Get("הסרה", "Remove"), true, () =>
          Run(Words.Get("מסיר", "Removing"), (say, stop) => Work.Uninstall(Path.GetFullPath(_choices.Folder).TrimEnd('\\'), all, say), () =>
              Page(Words.Get("הוסר", "Removed"), Say(all ? "" : Words.Get("הנתונים של האפליקציות נשארו, למקרה של התקנה מחדש.", "The data of the apps stays, in case you install again."), 14.5, _soft),
                  Press(Words.Get("סגירה", "Close"), true, Close)), RemovePage)), Press(Words.Get("ביטול", "Cancel"), false, Close));
    }

    async void Run(string title, Action<Work.Progress, CancellationToken> work, Action done, Action back) {
      var column = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
      var words = Say("", 14.5, _soft);
      var number = Say("0%", 44, _text, true);
      number.FlowDirection = FlowDirection.LeftToRight;
      number.HorizontalAlignment = HorizontalAlignment.Left;
      var track = new Border { Height = 10, CornerRadius = new CornerRadius(5), Background = _line, Margin = new Thickness(0, 12, 0, 12) };
      var bar = new Border { CornerRadius = new CornerRadius(5), HorizontalAlignment = HorizontalAlignment.Left, Width = 0,
          Background = new LinearGradientBrush(Color.FromRgb(0x5B, 0x4B, 0xE0), Color.FromRgb(0xF0, 0x70, 0x9F), 0) };
      track.Child = bar;
      column.Children.Add(number);
      column.Children.Add(track);
      column.Children.Add(words);
      AutomationProperties.SetLiveSetting(words, AutomationLiveSetting.Polite);
      var stopper = _stop = new CancellationTokenSource();
      Page(title, column, _remove ? new Button[0] : new[] { Press(Words.Get("עצירה", "Stop"), false, () => stopper.Cancel()) });
      _busy = true;
      Exception wrong = null;
      try {
        await Task.Run(() => work((what, part) => Dispatcher.BeginInvoke((Action)(() => {
          words.Text = what;
          number.Text = (int)(part * 100) + "%";
          bar.BeginAnimation(WidthProperty, new DoubleAnimation(track.ActualWidth * part, TimeSpan.FromMilliseconds(250)));
        })), stopper.Token));
      } catch (Exception e) {
        wrong = e;
      }
      _busy = false;
      _stop = null;
      if (wrong == null) {
        done();
      } else if (wrong is OperationCanceledException) {
        back();
      } else {
        var said = wrong is Trouble ? wrong.Message : Words.Get("משהו השתבש: ", "Something went wrong: ") + wrong.Message;
        Page(Words.Get("זה לא הצליח", "That did not work"), Say(said, 14.5, _soft), Press(Words.Get("ניסיון נוסף", "Try again"), true, () => Run(title, work, done, back)),
            Press(Words.Get("חזרה", "Back"), false, back));
      }
    }

    [System.Runtime.InteropServices.DllImport("dwmapi")] static extern int DwmSetWindowAttribute(IntPtr w, int what, ref int value, int size);
  }
}
