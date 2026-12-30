// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Makes the Android folder from Google's image, as tools/make_root.sh does on Linux.
using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Text;
using System.Threading;

namespace Engine.Setup {
  sealed class Phone {
    readonly string _root;
    readonly Action<long> _wrote;
    readonly CancellationToken _stop;
    readonly SortedDictionary<string, string> _links = new SortedDictionary<string, string>(StringComparer.Ordinal);
    readonly byte[] _part = new byte[1 << 20];
    static readonly UTF8Encoding Text = new UTF8Encoding(false);

    public Phone(string root, Action<long> wrote, CancellationToken stop) {
      _root = root;
      _wrote = wrote;
      _stop = stop;
    }

    /// <summary>The place in Windows.  As in runtime/file.cc: characters that Windows does not allow go to a private range.</summary>
    public string Host(string path) {
      var w = new StringBuilder(path);
      for (int i = 0; i < w.Length; i++) {
        char c = w[i];
        bool ends = i + 1 == w.Length || path[i + 1] == '/';
        if (c == '/') w[i] = '\\';
        else if (c < 32 || "<>:\"|?*\\".IndexOf(c) >= 0 || ends && (c == '.' || c == ' ')) w[i] = (char)(c + 0xF000);
      }
      return @"\\?\" + _root + w.ToString().TrimEnd('\\');
    }

    void Write(string path, Stream from) {
      using (var to = new FileStream(Host(path), FileMode.Create, FileAccess.Write, FileShare.None, 1)) {
        for (int n; (n = from.Read(_part, 0, _part.Length)) > 0;) {
          _stop.ThrowIfCancellationRequested();
          to.Write(_part, 0, n);
          _wrote(n);
        }
      }
    }

    void Copy(Ext4 disk, Ext4.Node node, string to, Func<string, bool> skip) {
      if (skip != null && skip(to)) return;
      if (node.IsLink) {
        _links[to] = disk.Target(node);
      } else if (node.IsFolder) {
        Directory.CreateDirectory(Host(to));
        foreach (var one in disk.List(node)) Copy(disk, one, to + "/" + one.Name, skip);
      } else if (node.IsFile) {
        using (var s = disk.Open(node)) Write(to, s);
      }
    }

    static Ext4.Node Must(Ext4 disk, string path) {
      var node = disk.Find(path);
      if (node == null) throw new InvalidDataException("the image has no " + path);
      return node;
    }

    static bool InFolders(string path, params string[] folders) {
      return folders.Any(f => path == f || path.StartsWith(f + "/", StringComparison.Ordinal));
    }

    public void Make(Stream image, IDictionary<string, byte[]> parts) {
      foreach (var f in new[] { "/system/bin", "/apex", "/data", "/dev", "/linkerconfig", "/tmp" }) Directory.CreateDirectory(Host(f));
      var system = new Ext4(Partitions.Logical(image, "system"));
      foreach (var one in new[] { "lib64", "etc", "fonts", "framework", "usr", "build.prop", "bin/linker64", "bin/sh", "bin/toybox", "bin/toolbox" }) {
        Copy(system, Must(system, "/system/" + one), "/system/" + one, p =>
            InFolders(p, "/system/lib64/bootstrap", "/system/framework/x86_64", "/system/framework/x86", "/system/framework/oat"));
      }
      foreach (var one in system.List(Must(system, "/system/bin")).Where(n => !n.IsLink && (n.Name == "ping" || n.Name == "ping6"))) {
        Copy(system, one, "/system/bin/" + one.Name, p => false);
      }
      // ls, cat, getprop and the like are links to these two.
      foreach (var one in system.List(Must(system, "/system/bin")).Where(n => n.IsLink)) {
        string target = system.Target(one).Replace("/system/bin/", "");
        if (target == "toybox" || target == "toolbox") _links["/system/bin/" + one.Name] = target;
      }
      var names = new List<string>();
      foreach (var apex in system.List(Must(system, "/system/apex")).OrderBy(n => n.Name, StringComparer.Ordinal)) {
        if (!apex.Name.EndsWith(".apex") && !apex.Name.EndsWith(".capex")) continue;
        using (var file = system.Open(apex)) names.Add(Apex(file));
      }
      // Android's own keepers of the people and of the appointments that all apps share.
      foreach (var one in new[] { new[] { "ContactsProvider", "com.android.providers.contacts" }, new[] { "CalendarProvider", "com.android.providers.calendar" } }) {
        Directory.CreateDirectory(Host("/system/app/" + one[1]));
        using (var s = system.Open(Must(system, "/system/priv-app/" + one[0] + "/" + one[0] + ".apk"))) Write("/system/app/" + one[1] + "/base.apk", s);
      }
      var product = new Ext4(Partitions.Logical(image, "product"));
      Directory.CreateDirectory(Host("/system/app/com.android.webview"));
      using (var s = product.Open(Must(product, "/app/webview/webview.apk"))) Write("/system/app/com.android.webview/base.apk", s);
      // Its sounds: for alarms, messages, calls and the camera.  (Two names that differ only in capitals are one in Windows: the first.)
      foreach (var folder in new[] { "alarms", "notifications", "ringtones", "ui" }) {
        string to = "/product/media/audio/" + folder;
        Directory.CreateDirectory(Host(to));
        var have = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var one in product.List(Must(product, "/media/audio/" + folder)).OrderBy(n => n.Name, StringComparer.Ordinal)) {
          if (one.IsFile && have.Add(one.Name)) Copy(product, one, to + "/" + one.Name, null);
        }
      }

      File.WriteAllBytes(Host("/android.env"), parts["android.env"]);
      File.WriteAllBytes(Host("/system/etc/public.libraries.txt"), parts["public.libraries.txt"]);
      Linker(Text.GetString(parts["ld.config.txt"]), names);
      BootJars();
      Configure(parts["engine.prop"]);
      _links["/bin"] = "/system/bin";
      _links["/etc"] = "/system/etc";
      File.WriteAllText(Host("/links.txt"), string.Concat(_links.Select(l => l.Key + "\t" + l.Value + "\n")), Text);
    }

    static byte[] All(ZipArchiveEntry entry) {
      using (var s = entry.Open()) using (var m = new MemoryStream()) {
        s.CopyTo(m);
        return m.ToArray();
      }
    }

    string Apex(Stream file) {
      using (var zip = new ZipArchive(file, ZipArchiveMode.Read)) {
        var inner = zip.GetEntry("original_apex");
        if (inner != null) using (var s = new MemoryStream(All(inner))) return Apex(s);
        // The first field of the manifest is the name.
        var manifest = All(zip.GetEntry("apex_manifest.pb"));
        var name = Encoding.ASCII.GetString(manifest, 2, manifest[1]);
        if (name.Any(c => !(c < 128 && char.IsLetterOrDigit(c)) && c != '.' && c != '_')) throw new InvalidDataException("a strange apex");
        using (var s = new MemoryStream(All(zip.GetEntry("apex_payload.img")))) {
          var disk = new Ext4(s);
          var top = "/apex/" + name;
          Copy(disk, disk.Root, top, p =>
              InFolders(p, top + "/lost+found", top + "/priv-app", top + "/app", top + "/lib")
              || p != top && (p.EndsWith(".odex") || p.EndsWith(".vdex") || p.EndsWith(".art") || p.EndsWith(".oat")));
        }
        return name;
      }
    }

    /// <summary>Every apex is a place to find libraries, and a namespace that code asks for.</summary>
    void Linker(string start, List<string> names) {
      var all = new StringBuilder(start.Replace("\r", ""));
      foreach (var name in names) {
        if (!Directory.Exists(Host("/apex/" + name + "/lib64"))) continue;
        var space = name.Replace('.', '_');
        if (new[] { "com_android_art", "com_android_i18n", "com_android_conscrypt", "com_android_os_statsd" }.Contains(space)) continue;
        all.Append("additional.namespaces += " + space + "\n");
        all.Append("namespace.default.search.paths += /apex/" + name + "/${LIB}\n");
        all.Append("namespace." + space + ".isolated = false\n");
        all.Append("namespace." + space + ".visible = true\n");
        all.Append("namespace." + space + ".links = default\n");
        all.Append("namespace." + space + ".link.default.allow_all_shared_libs = true\n");
      }
      File.WriteAllText(Host("/linkerconfig/ld.config.txt"), all.ToString(), Text);
    }

    /// <summary>All jars that apps see as a part of Android, in the order Android has them.</summary>
    void BootJars() {
      const string List = "/etc/classpaths/bootclasspath.pb";
      var files = new List<string> { "/apex/com.android.art" + List, "/system" + List };
      files.AddRange(Directory.GetDirectories(Host("/apex")).Select(f => "/apex/" + Path.GetFileName(f) + List)
          .OrderBy(f => f, StringComparer.Ordinal).Where(f => f != files[0] && File.Exists(Host(f))));
      var jars = new List<string>();
      foreach (var file in files) {
        var d = File.ReadAllBytes(Host(file));
        // Entries of the list, each beginning with the path: tag, length, path.
        for (int i = 0; i + 2 < d.Length; i++) {
          if (d[i] != 10 || d[i + 2] != '/' || i + 2 + d[i + 1] > d.Length) continue;
          var name = Encoding.ASCII.GetString(d, i + 2, d[i + 1]);
          if (name.EndsWith(".jar") && name.All(c => c >= ' ' && c <= '~') && !jars.Contains(name)) jars.Add(name);
        }
      }
      if (jars.Count < 10) throw new InvalidDataException("no list of the parts of Android");
      File.WriteAllText(Host("/system/etc/boot_class_path.txt"), string.Join(":", jars) + "\n", Text);
    }

    /// <summary>What may change with a new version of the engine, without Google's image.</summary>
    public void Configure(byte[] own) {
      var lines = File.ReadAllLines(Host("/system/build.prop")).Concat(Text.GetString(own).Split('\n'));
      File.WriteAllBytes(Host("/dev/__properties__"), Properties.Make(lines));
    }
  }

  /// <summary>Makes /dev/__properties__, as tools/make_properties.py does.</summary>
  static class Properties {
    const int Header = 128, NodeSize = 20, Info = 96, Longest = 92;

    sealed class Item {
      public byte[] Name, Value;
      public readonly Dictionary<string, Item> Inside = new Dictionary<string, Item>();
    }

    public static byte[] Make(IEnumerable<string> lines) {
      var values = new Dictionary<string, string>();
      foreach (var raw in lines) {
        var line = raw.Trim();
        int equal = line.IndexOf('=');
        if (equal < 0 || line.StartsWith("#") || line.StartsWith("import ")) continue;
        var name = line.Substring(0, equal);
        values[name.EndsWith("?") ? name.Substring(0, name.Length - 1) : name] = line.Substring(equal + 1);
      }
      var tree = new Dictionary<string, Item>();
      foreach (var v in values) {
        var level = tree;
        Item item = null;
        foreach (var part in v.Key.Split('.')) {
          if (!level.TryGetValue(part, out item)) level[part] = item = new Item();
          level = item.Inside;
        }
        item.Name = Encoding.UTF8.GetBytes(v.Key);
        item.Value = Encoding.UTF8.GetBytes(v.Value);
      }
      var data = new List<byte>(new byte[NodeSize + Longest]);
      Add(data, 16, Ordered(tree));
      var result = new byte[1 << 17];
      BitConverter.GetBytes(data.Count).CopyTo(result, 0);
      BitConverter.GetBytes(0x504F5250u).CopyTo(result, 8);
      BitConverter.GetBytes(0xFC6ED0ABu).CopyTo(result, 12);
      data.CopyTo(result, Header);
      return result;
    }

    static int Allocate(List<byte> data, params byte[][] parts) {
      int at = data.Count;
      foreach (var p in parts) data.AddRange(p);
      while (data.Count % 4 != 0) data.Add(0);
      return at;
    }

    static void Link(List<byte> data, int place, int target) {
      var b = BitConverter.GetBytes(target);
      for (int i = 0; i < 4; i++) data[place + i] = b[i];
    }

    // Shorter names first, as the C library compares them.
    static List<KeyValuePair<byte[], Item>> Ordered(Dictionary<string, Item> tree) {
      return tree.Select(t => new KeyValuePair<byte[], Item>(Encoding.UTF8.GetBytes(t.Key), t.Value))
          .OrderBy(t => t.Key.Length).ThenBy(t => Encoding.UTF8.GetString(t.Key), StringComparer.Ordinal).ToList();
    }

    static byte[] Padded(byte[] text, int size) {
      var b = new byte[size];
      text.CopyTo(b, 0);
      return b;
    }

    /// <summary>Puts a balanced tree of names where the offset at `place` points.</summary>
    static void Add(List<byte> data, int place, List<KeyValuePair<byte[], Item>> names) {
      if (names.Count == 0) return;
      int middle = names.Count / 2;
      var name = names[middle].Key;
      var item = names[middle].Value;
      int node = Allocate(data, BitConverter.GetBytes(name.Length), new byte[16], name, new byte[1]);
      Link(data, place, node);
      if (item.Value != null) {
        if (item.Value.Length < Longest) {
          Link(data, node + 4, Allocate(data, BitConverter.GetBytes(item.Value.Length << 24), Padded(item.Value, Longest),
              item.Name, new byte[1]));
        } else {
          var error = Encoding.ASCII.GetBytes("Must use __system_property_read_callback() to read");
          int offset = Allocate(data, new byte[Info], item.Name, new byte[1]);
          int distance = Allocate(data, item.Value, new byte[1]) - offset;
          var info = BitConverter.GetBytes(error.Length << 24 | 1 << 16).Concat(Padded(error, 56))
              .Concat(BitConverter.GetBytes(distance)).ToArray();
          for (int i = 0; i < info.Length; i++) data[offset + i] = info[i];
          Link(data, node + 4, offset);
        }
      }
      Add(data, node + 8, names.GetRange(0, middle));
      Add(data, node + 12, names.GetRange(middle + 1, names.Count - middle - 1));
      Add(data, node + 16, Ordered(item.Inside));
    }
  }
}
