// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// Reads the disk image of an Android phone: its partitions, and the ext4 file
// systems in them.  Nothing is mounted and nothing needs an administrator.
using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace Engine.Setup {
  static class Raw {
    public static byte[] Read(Stream s, long at, int size) {
      var b = new byte[size];
      s.Position = at;
      for (int n = 0; n < size;) {
        int k = s.Read(b, n, size - n);
        if (k <= 0) throw new InvalidDataException("the image ends too early");
        n += k;
      }
      return b;
    }
    public static uint U32(byte[] b, int at) { return BitConverter.ToUInt32(b, at); }
    public static ushort U16(byte[] b, int at) { return BitConverter.ToUInt16(b, at); }
    public static long I64(byte[] b, int at) { return BitConverter.ToInt64(b, at); }
  }

  /// <summary>Parts of another stream, one after the other.</summary>
  sealed class Pieces : Stream {
    struct Piece { public long Start, From, Size; }  // From is -1 for zeros
    readonly Stream _source;
    readonly List<Piece> _all = new List<Piece>();
    long _length, _at;

    public Pieces(Stream source) { _source = source; }
    public void Add(long from, long size) {
      _all.Add(new Piece { Start = _length, From = from, Size = size });
      _length += size;
    }
    public override int Read(byte[] buffer, int offset, int count) {
      if (_at >= _length || count == 0) return 0;
      int low = 0, high = _all.Count - 1;
      while (low < high) {
        int middle = (low + high + 1) / 2;
        if (_all[middle].Start <= _at) low = middle; else high = middle - 1;
      }
      var p = _all[low];
      long inside = _at - p.Start;
      int n = (int)Math.Min(count, p.Size - inside);
      if (p.From < 0) {
        Array.Clear(buffer, offset, n);
      } else {
        _source.Position = p.From + inside;
        n = _source.Read(buffer, offset, n);
      }
      _at += n;
      return n;
    }
    public override long Position { get { return _at; } set { _at = value; } }
    public override long Length { get { return _length; } }
    public override bool CanRead { get { return true; } }
    public override bool CanSeek { get { return true; } }
    public override bool CanWrite { get { return false; } }
    public override long Seek(long offset, SeekOrigin origin) {
      return _at = origin == SeekOrigin.Begin ? offset : origin == SeekOrigin.Current ? _at + offset : _length + offset;
    }
    public override void Flush() { }
    public override void SetLength(long value) { throw new NotSupportedException(); }
    public override void Write(byte[] b, int o, int c) { throw new NotSupportedException(); }
  }

  static class Partitions {
    /// <summary>A logical partition of the "super" partition, such as "system".</summary>
    public static Stream Logical(Stream disk, string wanted) {
      long super = 0;
      var header = Raw.Read(disk, 512, 92);
      if (Encoding.ASCII.GetString(header, 0, 8) == "EFI PART") {
        long table = Raw.I64(header, 72);
        uint count = Raw.U32(header, 80), size = Raw.U32(header, 84);
        if (count > 1024 || size < 128 || size > 4096) throw new InvalidDataException("the table of partitions");
        for (uint i = 0; i < count; i++) {
          var entry = Raw.Read(disk, table * 512 + i * size, (int)size);
          if (Encoding.Unicode.GetString(entry, 56, 72).TrimEnd('\0') == "super") super = Raw.I64(entry, 32) * 512;
        }
      }
      var raw = Raw.Read(disk, super + 12288, 1 << 20);
      if (Encoding.ASCII.GetString(raw, 0, 4) != "0PLA") throw new InvalidDataException("no list of logical partitions");
      int start = (int)Raw.U32(raw, 8);
      int parts = start + (int)Raw.U32(raw, 80), partCount = (int)Raw.U32(raw, 84), partSize = (int)Raw.U32(raw, 88);
      int extents = start + (int)Raw.U32(raw, 92), extentSize = (int)Raw.U32(raw, 100);
      for (int i = 0; i < partCount; i++) {
        int at = parts + i * partSize;
        if (Encoding.ASCII.GetString(raw, at, 36).TrimEnd('\0') != wanted) continue;
        uint first = Raw.U32(raw, at + 40), number = Raw.U32(raw, at + 44);
        var result = new Pieces(disk);
        for (uint k = first; k < first + number; k++) {
          int e = extents + (int)k * extentSize;
          if (Raw.U32(raw, e + 8) != 0) throw new InvalidDataException("an unknown kind of partition");
          result.Add(super + Raw.I64(raw, e + 12) * 512, Raw.I64(raw, e) * 512);
        }
        return result;
      }
      throw new InvalidDataException("no partition " + wanted);
    }
  }

  sealed class Ext4 {
    public sealed class Node {
      public string Name;
      public uint Number;
      public ushort Mode;
      public long Size;
      public byte[] Map;
      public bool IsFolder { get { return (Mode & 0xF000) == 0x4000; } }
      public bool IsFile { get { return (Mode & 0xF000) == 0x8000; } }
      public bool IsLink { get { return (Mode & 0xF000) == 0xA000; } }
    }

    readonly Stream _s;
    readonly int _block, _inodeSize, _groupSize;
    readonly uint _perGroup;
    readonly byte[] _groups;

    public Ext4(Stream s) {
      _s = s;
      var b = Raw.Read(s, 1024, 1024);
      if (Raw.U16(b, 56) != 0xEF53) throw new InvalidDataException("not an ext4 file system");
      _block = 1024 << (int)Raw.U32(b, 24);
      _perGroup = Raw.U32(b, 40);
      _inodeSize = Raw.U16(b, 88);
      uint needs = Raw.U32(b, 96);
      _groupSize = (needs & 0x80) != 0 ? Raw.U16(b, 254) : 32;
      if (_block > 65536 || _perGroup == 0 || _inodeSize < 128) throw new InvalidDataException("a damaged file system");
      long groups = (Raw.U32(b, 0) + _perGroup - 1) / _perGroup;
      _groups = Raw.Read(s, (Raw.U32(b, 20) + 1L) * _block, checked((int)(groups * _groupSize)));
    }

    Node Inode(uint number, string name) {
      int group = (int)((number - 1) / _perGroup) * _groupSize;
      long table = Raw.U32(_groups, group + 8);
      if (_groupSize >= 64) table |= (long)Raw.U32(_groups, group + 40) << 32;
      var b = Raw.Read(_s, table * _block + (number - 1) % _perGroup * _inodeSize, 160 <= _inodeSize ? 160 : 128);
      var map = new byte[60];
      Array.Copy(b, 40, map, 0, 60);
      return new Node { Name = name, Number = number, Mode = Raw.U16(b, 0), Map = map,
                        Size = Raw.U32(b, 4) | (long)Raw.U32(b, 108) << 32 };
    }

    public Node Root { get { return Inode(2, ""); } }

    public Stream Open(Node node) {
      var blocks = new SortedDictionary<long, long[]>();  // first block in the file -> place, count
      Extents(node.Map, 0, blocks, 0);
      var result = new Pieces(_s);
      long at = 0, end = (node.Size + _block - 1) / _block, left = node.Size;
      Action<long, long> add = (from, count) => {
        long size = Math.Min(left, count * _block);
        if (size > 0) result.Add(from, size);
        left -= size;
      };
      foreach (var e in blocks) {
        if (e.Key > at) add(-1, e.Key - at);
        add(e.Value[0] < 0 ? -1 : e.Value[0] * _block, e.Value[1]);
        at = e.Key + e.Value[1];
      }
      if (at < end) add(-1, end - at);
      return result;
    }

    void Extents(byte[] b, int at, SortedDictionary<long, long[]> to, int depth) {
      if (Raw.U16(b, at) != 0xF30A || depth > 6) throw new InvalidDataException("a file without extents");
      int count = Raw.U16(b, at + 2), level = Raw.U16(b, at + 6);
      for (int i = 1; i <= count; i++) {
        int e = at + 12 * i;
        if (level == 0) {
          int size = Raw.U16(b, e + 4);
          bool empty = size > 32768;  // kept, but never written: zeros
          long place = (long)Raw.U16(b, e + 6) << 32 | Raw.U32(b, e + 8);
          to[Raw.U32(b, e)] = new[] { empty ? -1 : place, empty ? size - 32768 : size };
        } else {
          long place = (long)Raw.U16(b, e + 8) << 32 | Raw.U32(b, e + 4);
          Extents(Raw.Read(_s, place * _block, _block), 0, to, depth + 1);
        }
      }
    }

    public string Target(Node link) {
      if (link.Size < 60) return Encoding.UTF8.GetString(link.Map, 0, (int)link.Size);
      using (var s = Open(link)) return Encoding.UTF8.GetString(Raw.Read(s, 0, (int)link.Size));
    }

    public List<Node> List(Node folder) {
      var result = new List<Node>();
      using (var s = Open(folder)) {
        for (long block = 0; block < folder.Size; block += _block) {
          var b = Raw.Read(s, block, _block);
          for (int at = 0; at + 8 <= _block;) {
            uint number = Raw.U32(b, at);
            int size = Raw.U16(b, at + 4), length = b[at + 6];
            if (size < 8 || at + size > _block) break;
            var name = Encoding.UTF8.GetString(b, at + 8, Math.Min(length, size - 8));
            if (number != 0 && name != "." && name != "..") result.Add(Inode(number, name));
            at += size;
          }
        }
      }
      return result;
    }

    public Node Find(string path) {
      var node = Root;
      foreach (var part in path.Split(new[] { '/' }, StringSplitOptions.RemoveEmptyEntries)) {
        if (!node.IsFolder) return null;
        node = List(node).Find(n => n.Name == part);
        if (node == null) return null;
      }
      return node;
    }
  }
}
