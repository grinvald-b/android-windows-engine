// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
//
// /dev/binder, through which the processes of a phone call each other, after the driver of
// Linux (drivers/android/binder.c): objects that others call, numbers for those of others,
// calls inside of calls, answers, open files, counts of who still needs an object, and the
// news that a process has ended.
//
// An app has all system services in its own process and calls them directly, so this is only
// for services of the app that are in a process of their own.  The first process of the app
// has the Hub, which knows all calls; the others reach it through wire.cc.  Calls from one app to
// another pass through a Hub in a process of its own (phone.cc).
#include <string.h>

#include <algorithm>
#include <deque>
#include <set>

#include "binder.h"

namespace {


// ---------------------------------------------------------------- the Hub
constexpr size_t kMostMembers = 2000;
constexpr uint64_t kMostOwed = 32 << 20;  // to one process

struct Process;
struct Member;
struct Reference;

struct Node {  // an object that others can call
  Process* owner;  // null: it has ended
  uint64_t pointer, cookie;
  int strong = 0, weak = 0;              // numbers of others that mean it
  int own_strong = 0, own_weak = 0;      // calls on their way, and what the owner has not confirmed
  bool told_strong = false, told_weak = false;  // the owner keeps it for us
  bool asks_strong = false, asks_weak = false;  // it has not confirmed that yet
  bool queued = false;
  bool busy = false;              // a call without an answer runs; the next ones wait
  std::deque<struct Call*> later;
  std::set<Reference*> references;
};

struct Death {
  uint64_t cookie;
  Reference* of = nullptr;
  // kPast: its process has heard of it, and has not said yet that it may be forgotten.
  enum { kWaits, kQueued, kTold, kPast } state = kWaits;
  bool forget = false;
};

struct Reference {  // a number that a process has for an object of another one
  Process* holder;
  uint32_t number;
  Node* node;
  int strong = 0, weak = 0;
  Death* death = nullptr;
};

struct Held {  // by a call, as long as its data is there
  Node* node;       // an object that is at home there, or
  uint32_t number;  // a number
  bool strong;
};

struct Call {
  Member* from = nullptr;  // null: it wants no answer, or has gone
  Process* to_process = nullptr;
  Member* to = nullptr;
  Call* from_outer = nullptr;  // the calls that these threads are in
  Call* to_outer = nullptr;
  Node* target = nullptr;  // null: this is an answer
  uint32_t code = 0, flags = 0;
  int pid = 0;
  uint32_t user = 0;
  std::string data;
  std::vector<uint64_t> objects;
  std::vector<FileRef> files;
  std::vector<Held> held;
  uint64_t owed = 0;
};

struct Work {
  enum Kind { kCall, kTold, kNode, kDeath, kForgotten } kind;
  Call* call = nullptr;
  uint32_t what = 0;
  Node* node = nullptr;
  Death* death = nullptr;
  uint64_t cookie = 0;
};

struct Buffer {
  Node* target;
  bool one_way;
  std::vector<Held> held;
  uint64_t size;  // that its process owes
};

struct Member {  // a thread
  Process* process;
  int tid;
  bool looper = false, waits = false;
  std::deque<Work> work;
  Call* stack = nullptr;
};

struct Process {
  int pid;
  std::map<uint64_t, Node*> nodes;
  std::map<uint32_t, Reference*> references;
  std::map<Node*, Reference*> by_node;
  std::map<int, Member*> members;
  std::map<uint64_t, Death*> deaths;
  std::map<uint64_t, Buffer> buffers;
  std::deque<Work> work;
  uint32_t most = 0, started = 0, asked = 0;
  uint64_t moves = 0;
  // Who its calls come from: as each thread says, or always this user, or (a relay) as each call says.
  enum Kind { kFamily, kGuest, kRelay } kind = kFamily;
  uint32_t user = 0;
  uint64_t owed = 0;  // bytes for it that it has not freed
};

class Hub {
 public:
  Process* Join(int pid, Process::Kind kind, uint32_t user) {
    Lock lock(&lock_);
    Process* p = new Process{pid};
    p->kind = kind;
    p->user = user;
    return p;
  }

  // The number by which `to` knows an object of `from`.  (It has it for good once it says that it needs it.)
  uint32_t NumberFor(Process* from, uint64_t object, Process* to) {
    Lock lock(&lock_);
    return ReferenceTo(to, NodeOf(from, object, object))->number;
  }

  int OwnerOf(Process* p, uint32_t number) {
    Lock lock(&lock_);
    const auto it = p->references.find(number);
    return it == p->references.end() || !it->second->node->owner ? 0 : it->second->node->owner->pid;
  }

  void Leave(Process* p) {
    std::vector<FileRef> files;  // closed after the lock
    {
      Lock lock(&lock_);
      files_ = &files;
      while (!p->members.empty()) MemberEnds(p->members.begin()->second);
      for (auto& [pointer, n] : p->nodes) NodeEnds(n);
      p->nodes.clear();
      while (!p->work.empty()) {
        const Work w = p->work.front();
        p->work.pop_front();
        Undo(p, w);
      }
      for (auto& [id, b] : p->buffers) LetGo(p, b);
      p->buffers.clear();
      while (!p->references.empty()) {
        Reference* r = p->references.begin()->second;
        r->strong = r->weak = 0;
        Forget(r);
      }
      for (auto& [cookie, d] : p->deaths) delete d;
      files_ = nullptr;
      delete p;
    }
    FileChanged();
  }

  // Does what the thread wants, and then tells it something if there is anything.
  int64_t Exchange(Process* p, int tid, Packet& orders, bool reads, Packet* news) {
    std::vector<FileRef> files;
    int64_t result = 0;
    {
      Lock lock(&lock_);
      files_ = &files;
      Member*& found = p->members[tid];
      if (found == nullptr) {
        if (p->members.size() > kMostMembers) {
          p->members.erase(tid);
          files_ = nullptr;
          return -kEAGAIN;
        }
        found = new Member{p, tid};
      }
      Member* m = found;
      m->waits = false;
      bool lives = true;
      while (orders.at < orders.bytes.size() && orders.good && result == 0 && lives) {
        const Order o = orders.Get<Order>();
        if (!orders.good) break;
        if (o.command == kThreadExit) {
          MemberEnds(m);
          lives = false;
        } else {
          result = Do(m, o, orders);
        }
      }
      news->Put(p->moves);  // (what comes after this has not been seen)
      if (lives && reads && result == 0) {
        const size_t none = news->bytes.size();
        Tell(m, news);
        m->waits = news->bytes.size() == none && m->work.empty() && m->stack == nullptr && m->looper;
      }
      files_ = nullptr;
    }
    return result;
  }

  bool HasWork(Process* p) {
    Lock lock(&lock_);
    return !p->work.empty();
  }
  uint64_t Moves(Process* p) {
    Lock lock(&lock_);
    return p->moves;
  }

 private:
  static void Wake(Process* p) {
    p->moves++;
    FileChanged();
  }
  void Give(Process* p, Work w) {
    p->work.push_back(w);
    Wake(p);
  }
  void Give(Member* m, Work w) {
    m->work.push_back(w);
    Wake(m->process);
  }

  // ---- who needs what
  // The owner hears when the first one needs its object, and when nobody does any more.
  void Look(Node* n, Member* now = nullptr) {
    if (n->owner == nullptr) {
      if (n->references.empty() && n->own_strong == 0 && n->own_weak == 0 && !n->queued) delete n;
      return;
    }
    if (n->queued) return;
    const bool strong = n->strong > 0 || n->own_strong > 0, weak = strong || n->weak > 0 || n->own_weak > 0;
    if (strong == n->told_strong && weak == n->told_weak) {
      if (!weak) {
        n->owner->nodes.erase(n->pointer);
        delete n;
      }
      return;
    }
    n->queued = true;
    // (The thread that gives it away must keep it before it goes on.)
    if (now && now->process == n->owner) {
      Give(now, {Work::kNode, nullptr, 0, n});
    } else {
      Give(n->owner, {Work::kNode, nullptr, 0, n});
    }
  }

  Reference* ReferenceTo(Process* p, Node* n) {
    const auto it = p->by_node.find(n);
    if (it != p->by_node.end()) return it->second;
    uint32_t number = n == context_ ? 0 : 1;
    while (p->references.count(number)) number++;
    Reference* r = new Reference{p, number, n};
    p->references[number] = r;
    p->by_node[n] = r;
    n->references.insert(r);
    return r;
  }

  void Need(Reference* r, bool strong, Member* now = nullptr) {
    int& count = strong ? r->strong : r->weak;
    if (count++ == 0) {
      (strong ? r->node->strong : r->node->weak)++;
      Look(r->node, now);
    }
  }

  void Forget(Reference* r) {  // the last one is gone, or its process
    Node* n = r->node;
    Process* p = r->holder;
    if (Death* d = r->death) {
      d->of = nullptr;
      if (d->state == Death::kWaits || d->state == Death::kPast) {
        p->deaths.erase(d->cookie);
        delete d;
      }
    }
    p->references.erase(r->number);
    p->by_node.erase(n);
    n->references.erase(r);
    delete r;
    // What it still counted goes with it.
    n->strong = n->weak = 0;
    for (const Reference* other : n->references) {
      n->strong += other->strong > 0;
      n->weak += other->weak > 0;
    }
    Look(n);
  }

  void Release(Reference* r, bool strong) {
    int& count = strong ? r->strong : r->weak;
    if (count == 0) return;
    if (--count == 0) (strong ? r->node->strong : r->node->weak)--;
    if (r->strong == 0 && r->weak == 0) {
      Forget(r);
    } else {
      Look(r->node);
    }
  }

  void LetGo(Process* p, Buffer& b) {
    p->owed -= b.size;
    b.size = 0;
    for (const Held& h : b.held) {
      if (h.node) {
        (h.strong ? h.node->own_strong : h.node->own_weak)--;
        Look(h.node);
      } else {
        const auto it = p->references.find(h.number);
        if (it != p->references.end()) Release(it->second, h.strong);
      }
    }
    b.held.clear();
    if (Node* n = b.target) {
      if (b.one_way) {
        n->busy = false;
        if (!n->later.empty() && n->owner) {
          Call* next = n->later.front();
          n->later.pop_front();
          n->busy = true;
          Give(n->owner, {Work::kCall, next});
        }
      }
      b.target = nullptr;
      n->own_strong--;
      Look(n);
    }
  }

  // A call that nobody will do.
  void DropCall(Call* c) {
    files_->insert(files_->end(), c->files.begin(), c->files.end());
    Buffer b = {c->target, c->target && (c->flags & kOneWay), std::move(c->held), c->owed};
    if (c->to_process) LetGo(c->to_process, b);
    delete c;
  }

  // Who waits for the answer to this call, or to one that it was made in, hears that none comes.
  void Fail(Call* c, uint32_t what) {
    if (Member* from = c->from) {
      if (from->stack == c) from->stack = c->from_outer;
      Give(from, {Work::kTold, nullptr, what});
    }
  }

  void Undo(Process* p, const Work& w) {
    if (w.kind == Work::kCall) {
      if (w.call->target && !(w.call->flags & kOneWay)) Fail(w.call, kDeadReply);
      DropCall(w.call);
    } else if (w.kind == Work::kNode) {
      w.node->queued = false;
      Look(w.node);
    } else if (w.kind == Work::kDeath) {
      p->deaths.erase(w.death->cookie);
      if (w.death->of) w.death->of->death = nullptr;
      delete w.death;
    }
  }

  void MemberEnds(Member* m) {
    Process* p = m->process;
    for (Call* c = m->stack; c;) {
      if (c->to == m) {  // it was doing this one
        Call* next = c->to_outer;
        Fail(c, kDeadReply);
        // (The data stays until the process frees it, or ends.)
        delete c;
        c = next;
      } else {
        Call* next = c->from_outer;
        c->from = nullptr;
        // Nobody else has it when it waits nowhere and nobody does it: then its Work has it.
        c = next;
      }
    }
    m->stack = nullptr;
    while (!m->work.empty()) {
      const Work w = m->work.front();
      m->work.pop_front();
      // What is not for this thread alone goes to another one.
      if (w.kind == Work::kNode) {
        p->work.push_back(w);
      } else {
        Undo(p, w);
      }
    }
    p->members.erase(m->tid);
    delete m;
    Wake(p);
  }

  void NodeEnds(Node* n) {
    if (n == context_) context_ = nullptr;
    for (Call* c : n->later) n->owner->work.push_back({Work::kCall, c});  // (and Leave drops them)
    n->later.clear();
    n->owner = nullptr;
    n->own_strong++;  // (until this is done)

    for (Reference* r : n->references) {
      if (r->death && r->death->state == Death::kWaits) {
        r->death->state = Death::kQueued;
        Give(r->holder, {Work::kDeath, nullptr, 0, nullptr, r->death});
      }
    }
    n->own_strong--;
    if (!n->queued) Look(n);
  }

  // ---- what a thread wants
  int64_t Do(Member* m, const Order& o, Packet& all) {
    Process* p = m->process;
    const auto named = [&]() -> Reference* {
      const auto it = p->references.find(o.handle);
      if (it != p->references.end()) return it->second;
      return o.handle == 0 && context_ && context_->owner != p ? ReferenceTo(p, context_) : nullptr;
    };
    switch (o.command) {
      case kTransaction:
      case kReply: Transact(m, o, all); break;
      case kFreeBuffer: {
        const auto it = p->buffers.find(o.pointer);
        if (it == p->buffers.end()) break;
        Buffer b = std::move(it->second);
        p->buffers.erase(it);
        LetGo(p, b);
        break;
      }
      case kIncRefs:
      case kAcquire:
        if (Reference* r = named()) Need(r, o.command == kAcquire);
        break;
      case kRelease:
      case kDecRefs: {
        const auto it = p->references.find(o.handle);
        if (it != p->references.end()) Release(it->second, o.command == kRelease);
        break;
      }
      case kIncRefsDone:
      case kAcquireDone: {
        const auto it = p->nodes.find(o.pointer);
        if (it == p->nodes.end()) break;
        Node* n = it->second;
        bool& asks = o.command == kAcquireDone ? n->asks_strong : n->asks_weak;
        if (!asks) break;
        asks = false;
        (o.command == kAcquireDone ? n->own_strong : n->own_weak)--;
        Look(n);
        break;
      }
      case kRegisterLooper:
        if (p->asked > 0) p->asked--;
        p->started++;
        m->looper = true;
        break;
      case kEnterLooper: m->looper = true; break;
      case kExitLooper: m->looper = false; break;
      case kWatchDeath: {
        const auto it = p->references.find(o.handle);
        if (it == p->references.end() || it->second->death || p->deaths.count(o.cookie)) break;
        Death* d = new Death{o.cookie, it->second};
        p->deaths[o.cookie] = it->second->death = d;
        if (it->second->node->owner == nullptr) {
          d->state = Death::kQueued;
          Give(p, {Work::kDeath, nullptr, 0, nullptr, d});
        }
        break;
      }
      case kForgetDeath: {
        const auto it = p->deaths.find(o.cookie);
        if (it == p->deaths.end()) break;
        Death* d = it->second;
        if (d->state == Death::kTold || d->state == Death::kQueued) {
          d->forget = true;  // it hears of the end first, as with Linux, and then that it is forgotten
          if (d->of) d->of->death = nullptr;
          d->of = nullptr;
        } else {
          EndDeath(p, d);
        }
        break;
      }
      case kDeathDone: {
        const auto it = p->deaths.find(o.cookie);
        if (it == p->deaths.end() || it->second->state != Death::kTold) break;
        if (it->second->forget) {
          EndDeath(p, it->second);
        } else if (it->second->of) {
          it->second->state = Death::kPast;
        } else {  // (nobody can ask for it any more)
          delete it->second;
          p->deaths.erase(it);
        }
        break;
      }
      case kNodeGone: {
        const auto it = p->nodes.find(o.pointer);
        if (it == p->nodes.end()) break;
        Node* n = it->second;
        p->nodes.erase(it);
        NodeEnds(n);
        break;
      }
      case kMostThreads: p->most = o.handle; break;
      case kContext:
      case kContextToo:
        if (context_) return -kEBUSY;
        context_ = NodeOf(p, o.pointer, o.cookie);
        context_->own_strong++;
        context_->own_weak++;
        context_->told_strong = context_->told_weak = true;  // (it is kept without being asked)
        break;
      default: return -kEINVAL;
    }
    return 0;
  }

  void EndDeath(Process* p, Death* d) {
    if (d->of) d->of->death = nullptr;
    Give(p, {Work::kForgotten, nullptr, 0, nullptr, nullptr, d->cookie});
    p->deaths.erase(d->cookie);
    delete d;
  }

  Node* NodeOf(Process* p, uint64_t pointer, uint64_t cookie) {
    Node*& n = p->nodes[pointer];
    if (n == nullptr) n = new Node{p, pointer, cookie};
    return n;
  }

  void Transact(Member* m, const Order& o, Packet& all) {
    Process* p = m->process;
    const bool reply = o.command == kReply, one_way = !reply && (o.flags & kOneWay);
    Call* c = new Call;
    c->code = o.code;
    c->flags = o.flags;
    c->pid = p->kind == Process::kRelay ? static_cast<int>(o.pointer) : one_way ? 0 : p->pid;
    c->user = p->kind == Process::kGuest ? p->user : static_cast<uint32_t>(o.cookie);
    if (o.size <= all.bytes.size() - all.at) {
      c->data = all.bytes.substr(all.at, o.size);
      all.at += o.size;
    } else {
      all.good = false;
    }
    for (uint32_t i = 0; i < o.objects && all.good; i++) c->objects.push_back(all.Get<uint64_t>());
    bool whole = all.good && o.files <= std::max(o.objects, 1u);
    for (uint32_t i = 0; whole && i < o.files; i++) {
      c->files.push_back(all.GetFile());
      whole &= c->files.back() != nullptr;
    }

    uint32_t wrong = whole ? 0 : kFailedReply;
    Call* answered = nullptr;
    if (reply) {
      answered = m->stack;
      if (answered == nullptr || answered->to != m) {
        Log("binder: an answer without a question");
        Give(m, {Work::kTold, nullptr, kFailedReply});
        DropCall(c);
        return;
      }
      m->stack = answered->to_outer;
      c->to = answered->from;
      if (c->to == nullptr) {  // who asked has ended
        Give(m, {Work::kTold, nullptr, kDeadReply});
        delete answered;
        DropCall(c);
        return;
      }
      c->to_process = c->to->process;
    } else {
      Node* n = nullptr;
      const auto it = p->references.find(o.handle);
      if (it != p->references.end()) n = it->second->node;
      if (n == nullptr && o.handle == 0) n = context_;
      if (n == nullptr && !wrong) wrong = o.handle == 0 ? kDeadReply : kFailedReply;
      if (n && n->owner == nullptr) wrong = kDeadReply;
      if (n && n->owner == p) wrong = kFailedReply;  // (a program calls itself without us)
      if (!wrong) {
        c->to_process = n->owner;
        c->target = n;
        n->own_strong++;
        for (Call* outer = one_way ? nullptr : m->stack; outer; outer = outer->from == m ? outer->from_outer : outer->to_outer) {
          if (outer->from && outer->from != m && outer->from->process == c->to_process) {
            c->to = outer->from;  // it waits for us, so it does this meanwhile
            break;
          }
        }
      }
    }
    if (!wrong && c->to_process->owed + c->data.size() > kMostOwed) {
      Log("binder: process %d does not take what it is told", c->to_process->pid);
      wrong = kFailedReply;
    }
    if (!wrong) {
      c->owed = c->data.size();
      c->to_process->owed += c->owed;
      if (!Translate(m, c)) wrong = kFailedReply;
    }
    if (wrong) {
      if (reply) {
        Give(m, {Work::kTold, nullptr, kTransactionComplete});
        Fail(answered, wrong);
        delete answered;
      } else {
        Give(m, {Work::kTold, nullptr, wrong});
      }
      if (c->target && one_way) c->flags &= ~kOneWay;  // (it was not in the row)
      DropCall(c);
      return;
    }

    Give(m, {Work::kTold, nullptr, kTransactionComplete});
    if (reply) {
      if (c->to->stack == answered) c->to->stack = answered->from_outer;
      delete answered;
      Give(c->to, {Work::kCall, c});
    } else if (one_way) {
      if (c->target->busy) {
        c->target->later.push_back(c);
      } else {
        c->target->busy = true;
        Give(c->to_process, {Work::kCall, c});
      }
    } else {
      c->from = m;
      c->from_outer = m->stack;
      m->stack = c;
      if (c->to) {
        Give(c->to, {Work::kCall, c});
      } else {
        Give(c->to_process, {Work::kCall, c});
      }
    }
  }

  // Objects of the sender become numbers for the other one, and the other way round.
  bool Translate(Member* m, Call* c) {
    Process *p = m->process, *to = c->to_process;
    size_t files = 0;
    uint64_t end = 0;  // of the last one: if two were in the same place, one could be made into an address that nobody gave
    for (const uint64_t at : c->objects) {
      if (at < end || at % 4 != 0 || at > c->data.size() || c->data.size() - at < sizeof(Object)) return false;
      end = at + sizeof(Object);
      Object o;
      memcpy(&o, c->data.data() + at, sizeof o);
      if (o.type == kFd) {
        files++;
        continue;
      }
      const bool strong = o.type == kLocal || o.type == kHandle;
      Node* n = nullptr;
      if (o.type == kLocal || o.type == kWeakLocal) {
        if (o.value == 0 && o.cookie == 0) continue;  // none
        n = NodeOf(p, o.value, o.cookie);
      } else if (o.type == kHandle || o.type == kWeakHandle) {
        const auto it = p->references.find(static_cast<uint32_t>(o.value));
        n = it != p->references.end() ? it->second->node : static_cast<uint32_t>(o.value) == 0 ? context_ : nullptr;
        if (n == nullptr) return false;
      } else {
        Log("binder: an object of type %x is not known", o.type);
        return false;
      }
      if (n->owner == to) {
        o = {strong ? kLocal : kWeakLocal, o.flags, n->pointer, n->cookie};
        (strong ? n->own_strong : n->own_weak)++;
        c->held.push_back({n, 0, strong});
        Look(n, m);
      } else {
        Reference* r = ReferenceTo(to, n);
        o = {strong ? kHandle : kWeakHandle, o.flags, r->number, 0};
        Need(r, strong, m);
        c->held.push_back({nullptr, r->number, strong});
      }
      memcpy(c->data.data() + at, &o, sizeof o);
    }
    return files == c->files.size();
  }

  // ---- what a thread hears
  void Tell(Member* m, Packet* out) {
    Process* p = m->process;
    const size_t start = out->bytes.size();
    for (int told = 0; told < 6;) {  // (at most nine then: all fits in the 256 bytes that programs read)
      std::deque<Work>* from = !m->work.empty() ? &m->work : m->stack == nullptr && m->looper && !p->work.empty() ? &p->work : nullptr;
      if (from == nullptr) break;
      const Work w = from->front();
      from->pop_front();
      Report n = {};
      if (w.kind == Work::kTold) {
        n.what = w.what;
      } else if (w.kind == Work::kNode) {
        told += TellNode(w.node, out);
        continue;
      } else if (w.kind == Work::kDeath) {
        n.what = kDeadBinder;
        n.cookie = w.death->cookie;
        w.death->state = Death::kTold;
      } else if (w.kind == Work::kForgotten) {
        n.what = kDeathForgotten;
        n.cookie = w.cookie;
      } else {
        TellCall(m, w.call, out);
        break;  // (one at a time)
      }
      told++;
      out->Put(n);
    }
    if (out->bytes.size() == start || !m->looper || p->asked > 0 || p->started >= p->most) return;
    for (const auto& [tid, other] : p->members) {
      if (other != m && other->waits) return;
    }
    p->asked++;
    Report more = {};
    more.what = kSpawnLooper;
    out->bytes.insert(start, reinterpret_cast<const char*>(&more), sizeof more);
  }

  int TellNode(Node* n, Packet* out) {
    n->queued = false;
    if (n->owner == nullptr) {
      Look(n);
      return 0;
    }
    const bool strong = n->strong > 0 || n->own_strong > 0, weak = strong || n->weak > 0 || n->own_weak > 0;
    int told = 0;
    const auto say = [&](uint32_t what) {
      Report news = {};
      news.what = what;
      news.pointer = n->pointer;
      news.cookie = n->cookie;
      out->Put(news);
      told++;
    };
    if (weak && !n->told_weak) {
      n->told_weak = n->asks_weak = true;
      n->own_weak++;
      say(kTellIncRefs);
    }
    if (strong && !n->told_strong) {
      n->told_strong = n->asks_strong = true;
      n->own_strong++;
      say(kTellAcquire);
    }
    if (!strong && n->told_strong) {
      n->told_strong = false;
      say(kTellRelease);
    }
    if (!weak && n->told_weak) {
      n->told_weak = false;
      say(kTellDecRefs);
    }
    if (!weak) Look(n);  // nobody has it any more
    return told;
  }

  void TellCall(Member* m, Call* c, Packet* out) {
    Process* p = m->process;
    Report n = {};
    n.what = c->target ? kTellTransaction : kTellReply;
    n.code = c->code;
    n.flags = c->flags;
    n.pid = c->pid;
    n.user = c->user;
    if (c->target) {
      n.pointer = c->target->pointer;
      n.cookie = c->target->cookie;
    }
    n.buffer = ++last_buffer_;
    n.size = c->data.size();
    n.objects = static_cast<uint32_t>(c->objects.size());
    n.files = static_cast<uint32_t>(c->files.size());
    out->Put(n);
    out->bytes += c->data;
    for (uint64_t at : c->objects) out->Put(at);
    out->files.insert(out->files.end(), c->files.begin(), c->files.end());
    const bool one_way = c->flags & kOneWay;
    p->buffers[n.buffer] = {c->target, c->target && one_way, std::move(c->held), c->owed};
    c->owed = 0;
    if (c->target && !one_way) {
      c->data.clear();
      c->files.clear();
      c->to = m;
      c->to_outer = m->stack;
      m->stack = c;
    } else {
      delete c;
    }
  }

  SRWLOCK lock_ = SRWLOCK_INIT;
  Node* context_ = nullptr;
  uint64_t last_buffer_ = 0;
  std::vector<FileRef>* files_ = nullptr;
};

Hub& TheHub(bool of_hardware) {
  static Hub* const hubs = new Hub[2];
  return hubs[of_hardware];
}

// ---------------------------------------------------------------- the memory for what comes
// In a part of our memory that is asked for once, since calls are many and small.
class Room {
 public:
  uint64_t Take(uint64_t size, uint64_t id) {
    size = std::max<uint64_t>(16, (size + 15) & ~15ull);
    Lock lock(&lock_);
    uint64_t at = 0;
    for (auto it = free_.begin(); it != free_.end(); ++it) {
      if (it->second < size) continue;
      at = it->first;
      const uint64_t rest = it->second - size;
      free_.erase(it);
      if (rest) free_[at + size] = rest;
      break;
    }
    if (at == 0) {
      const uint64_t whole = std::max<uint64_t>(size, 1 << 20);
      const int64_t more = Map(0, whole, kProtRead | kProtWrite, kMapPrivate | kMapAnonymous, nullptr, 0);
      if (more < 0) return 0;
      NameMemory(more, whole, "[anon:binder]");
      at = more;
      if (whole > size) free_[at + size] = whole - size;
    }
    used_[at] = {size, id};
    return at;
  }
  uint64_t GiveBack(uint64_t at) {  // which one it was, or 0
    Lock lock(&lock_);
    const auto it = used_.find(at);
    if (it == used_.end()) return 0;
    auto [size, id] = it->second;
    used_.erase(it);
    auto next = free_.emplace(at, size).first;
    auto after = std::next(next);
    if (after != free_.end() && at + size == after->first) {
      next->second += after->second;
      free_.erase(after);
    }
    if (next != free_.begin()) {
      auto before = std::prev(next);
      if (before->first + before->second == at) {
        before->second += next->second;
        free_.erase(next);
      }
    }
    return id;
  }

 private:
  SRWLOCK lock_ = SRWLOCK_INIT;
  std::map<uint64_t, uint64_t> free_;
  std::map<uint64_t, std::pair<uint64_t, uint64_t>> used_;
};

// ---------------------------------------------------------------- the file that a program opens
class Binder : public File {
 public:
  int64_t Read(void*, uint64_t, int64_t) override { return 0; }  // an empty mapping
  int64_t Write(const void*, uint64_t, int64_t) override { return -kEINVAL; }
  int64_t GetStat(Stat* out) override {
    *out = {};
    out->ino = 1;
    out->nlink = 1;
    out->mode = 0020666;
    out->rdev = 0x0A00 | 57;
    out->blksize = 4096;
    return 0;
  }
  int Sort() override { return kBinder; }

  int64_t Ioctl(uint64_t request, uint64_t argument) override {
    Order o = {static_cast<uint32_t>(request)};
    switch (o.command) {
      case 0xC0046209: return WriteGuest(argument, int32_t{8}) ? 0 : -kEFAULT;  // the version
      case 0xC0306201: return Exchange(argument);
      case 0x40046210: return 0;  // report floods of calls
      case kMostThreads:
        if (!ReadGuest(argument, &o.handle)) return -kEFAULT;
        return Send(o);
      case kContextToo: {
        Object object;
        if (!ReadGuest(argument, &object)) return -kEFAULT;
        o.pointer = object.value;
        o.cookie = object.cookie;
        return Send(o);
      }
      case kContext:
      case kThreadExit: return Send(o);
      default: return -kEINVAL;
    }
  }

 protected:
  // One question to the Hub.  In the answer: how far it was then (Moves), and the Report.
  virtual int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) = 0;

 private:
  int64_t Send(const Order& o) {
    Packet orders, news;
    orders.Put(o);
    return Ask(CurrentThread()->tid, orders, false, &news);
  }

  // The commands of the program, with all that they point to.
  int64_t Collect(WriteRead* w, Packet* orders) {
    while (w->write_consumed + 4 <= w->write_size) {
      uint64_t at = w->write_buffer + w->write_consumed;
      Order o = {};
      if (!ReadGuest(at, &o.command)) return -kEFAULT;
      at += 4;
      const uint32_t size = o.command >> 16 & 0x3FFF;
      bool good = true;
      if (o.command == kTransactionSg || o.command == kReplySg) o.command = o.command == kReplySg ? kReply : kTransaction;
      if (o.command == kTransaction || o.command == kReply) {
        if (int64_t e = CollectCall(at, &o, orders)) return e;
      } else {
        if (o.command == kFreeBuffer) {
          uint64_t place;
          good = ReadGuest(at, &place);
          o.pointer = good ? room_.GiveBack(place) : 0;
          if (good && o.pointer == 0) Log("binder: %llx is no data of a call", place);
        } else if (size == 4) {
          good = ReadGuest(at, &o.handle);
        } else if (size == 12) {
          good = ReadGuest(at, &o.handle) && ReadGuest(at + 4, &o.cookie);
        } else if (size == 8) {
          good = ReadGuest(at, &o.cookie);
        } else if (size == 16) {
          good = ReadGuest(at, &o.pointer) && ReadGuest(at + 8, &o.cookie);
        }
        if (!good) return -kEFAULT;
        orders->Put(o);
      }
      w->write_consumed += 4 + size;
    }
    return 0;
  }

  int64_t CollectCall(uint64_t at, Order* o, Packet* orders) {
    TransactionData t;
    if (!ReadGuest(at, &t)) return -kEFAULT;
    o->handle = static_cast<uint32_t>(t.target);
    o->code = t.code;
    o->flags = t.flags;
    o->cookie = ActsAs(CurrentThread());
    o->size = t.data_size;
    o->objects = static_cast<uint32_t>(t.offsets_size / 8);
    std::vector<FileRef> files;
    bool good = t.data_size <= kLargest && t.offsets_size <= kLargest;
    if (!good) Log("binder: a call of %llu bytes is too large", t.data_size);
    good = good && (t.data_size == 0 || Usable(t.data, t.data_size, kProtRead)) &&
           (t.offsets_size == 0 || Usable(t.offsets, t.offsets_size, kProtRead));
    for (uint32_t i = 0; good && i < o->objects; i++) {
      const uint64_t place = reinterpret_cast<const uint64_t*>(t.offsets)[i];
      Object object;
      good = place <= t.data_size && t.data_size - place >= sizeof object;
      if (!good) break;
      memcpy(&object, reinterpret_cast<const char*>(t.data) + place, sizeof object);
      if (object.type != kFd) continue;
      files.push_back(GetFile(static_cast<int>(object.value)));
      good = files.back() != nullptr;
    }
    if (!good) {  // the Hub answers that it failed: one file too many, which is none
      o->size = o->objects = 0;
      files.assign(1, nullptr);
    }
    o->files = static_cast<uint32_t>(files.size());
    orders->Put(*o);
    if (good && o->size) orders->Put(reinterpret_cast<const void*>(t.data), o->size);
    if (good && o->objects) orders->Put(reinterpret_cast<const void*>(t.offsets), o->objects * 8);
    orders->files.insert(orders->files.end(), files.begin(), files.end());
    return 0;
  }

  int64_t Exchange(uint64_t argument) {
    WriteRead w;
    if (!ReadGuest(argument, &w)) return -kEFAULT;
    Packet orders;
    int64_t result = Collect(&w, &orders);
    const bool reads = w.read_size >= 256 && result == 0;
    Thread* t = CurrentThread();
    while (result == 0) {
      const uint32_t seen = FileChanges();
      Packet news;
      result = Ask(t->tid, orders, reads, &news);
      orders = Packet();
      const uint64_t moves = news.Get<uint64_t>();
      if (result != 0 || !reads) break;
      if (news.at < news.bytes.size()) {
        result = Render(news, &w);
        break;
      }
      if (flags & 04000) {
        result = -kEAGAIN;
      } else {
        result = WaitForNews(t, moves, seen);
      }
    }
    return WriteGuest(argument, w) ? result : -kEFAULT;
  }

  int64_t WaitForNews(Thread* t, uint64_t moves, uint32_t seen) {
    for (;; seen = FileChanges()) {
      if (Moves() != moves) return 0;
      if (Poll(8)) return -kEIO;  // the first process has ended, and this one is about to
      if (t->pending & ~t->signal_mask) return -kEINTR;
      WaitForFileChange(seen, UINT64_MAX);
    }
  }

  int64_t Render(Packet& news, WriteRead* w) {
    std::string out;
    const auto put = [&](const auto& v) { out.append(reinterpret_cast<const char*>(&v), sizeof v); };
    put(static_cast<uint32_t>(kNoop));
    while (news.at < news.bytes.size() && news.good) {
      const Report n = news.Get<Report>();
      put(n.what);
      if (n.what == kTellTransaction || n.what == kTellReply) {
        const uint64_t size = (n.size + 7) & ~7ull, all = size + n.objects * 8ull;
        const uint64_t at = room_.Take(all, n.buffer);
        if (at == 0) return -kENOMEM;
        char* data = reinterpret_cast<char*>(at);
        news.Get(data, n.size);
        news.Get(data + size, n.objects * 8ull);
        for (uint32_t i = 0; i < n.objects; i++) {
          const uint64_t place = reinterpret_cast<const uint64_t*>(data + size)[i];
          Object object;
          memcpy(&object, data + place, sizeof object);
          if (object.type != kFd) continue;
          const FileRef file = news.GetFile();
          object.value = static_cast<uint32_t>(file ? AddFile(file, true) : -kEBADF);
          memcpy(data + place, &object, sizeof object);
        }
        put(TransactionData{n.pointer, n.cookie, n.code, n.flags, n.pid, n.user, n.size, n.objects * 8ull, at, at + size});
      } else if (n.what == kDeadBinder || n.what == kDeathForgotten) {
        put(n.cookie);
      } else if ((n.what >> 16 & 0x3FFF) == 16) {
        put(n.pointer);
        put(n.cookie);
      }
    }
    if (out.size() > w->read_size || !Usable(w->read_buffer, out.size(), kProtWrite)) return -kEFAULT;
    memcpy(reinterpret_cast<void*>(w->read_buffer), out.data(), out.size());
    w->read_consumed = out.size();
    return 0;
  }

  Room room_;
};

class NearBinder : public Binder {
 public:
  NearBinder(Hub& hub, int pid, Process::Kind kind = Process::kFamily, uint32_t user = 0) : hub_(hub), process_(hub.Join(pid, kind, user)) {}
  ~NearBinder() override {
    if (process_) hub_.Leave(process_);
  }
  Process* process() { return process_; }
  // As if it had ended, though somebody may still look at it.
  void Leave() {
    Process* gone;
    {
      Lock lock(&end_);
      gone = process_;
      process_ = nullptr;
    }
    if (gone) hub_.Leave(gone);
  }
  int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) override {
    const Shared lock(&end_);
    return process_ ? hub_.Exchange(process_, tid, orders, reads, news) : -kEPIPE;
  }
  int Poll(int events) override {
    const Shared lock(&end_);
    return process_ && hub_.HasWork(process_) ? events & 1 : 0;
  }
  uint64_t Moves() override {
    const Shared lock(&end_);
    return process_ ? hub_.Moves(process_) : UINT64_MAX;
  }

 private:
  struct Shared {
    explicit Shared(SRWLOCK* l) : lock(l) { AcquireSRWLockShared(lock); }
    ~Shared() { ReleaseSRWLockShared(lock); }
    Shared(const Shared&) = delete;
    SRWLOCK* lock;
  };
  Hub& hub_;
  Process* process_;
  SRWLOCK end_ = SRWLOCK_INIT;  // shared as long as somebody looks at process_
};

std::weak_ptr<NearBinder> g_own;  // that of the program itself, in the first process

class FarBinder : public Binder {
 public:
  explicit FarBinder(RemoteLink link) : link_(std::move(link)) {}
  RemoteState* Elsewhere() override { return link_.get(); }
  int64_t Ask(int tid, Packet& orders, bool reads, Packet* news) override {
    Packet question;
    question.Put(tid);
    question.Put(reads);
    question.bytes += orders.bytes;
    question.files = std::move(orders.files);
    const int64_t result = link_.AskItsSort(question, news);
    // The process with the binder has ended.  Android's threads for binder go home at this answer.
    return result == -kEPIPE ? -kECONNREFUSED : result;
  }
  int Poll(int events) override { return link_.Mask() & (events | 0x18); }
  uint64_t Moves() override { return link_.Moves(); }

 private:
  RemoteLink link_;
};

}  // namespace

FileRef NewBinder(bool of_hardware) {
  if (!of_hardware) {
    const DWORD first = FirstProcess();
    if (first != 0 && first != GetCurrentProcessId()) {
      // (Only an app with services in other processes answers.)
      if (FileRef theirs = AskForBinder(first, g_pid)) return theirs;
    }
  }
  const auto own = std::make_shared<NearBinder>(TheHub(of_hardware), g_pid);
  if (!of_hardware && g_own.expired()) g_own = own;
  return own;
}

FileRef NewBinderOf(int pid, uint32_t user) { return std::make_shared<NearBinder>(TheHub(false), pid, Process::kGuest, user); }
FileRef NewRelay() { return std::make_shared<NearBinder>(TheHub(false), g_pid, Process::kRelay); }
void CloseRelay(File* relay) {
  if (NearBinder* b = dynamic_cast<NearBinder*>(relay)) b->Leave();
}
int OwnerOf(File* binder, uint32_t number) {
  NearBinder* b = dynamic_cast<NearBinder*>(binder);
  return b && b->process() ? TheHub(false).OwnerOf(b->process(), number) : 0;
}
int64_t NumberOf(File* relay, uint64_t object) {
  NearBinder* b = dynamic_cast<NearBinder*>(relay);
  const std::shared_ptr<NearBinder> own = g_own.lock();
  if (!b || !b->process() || !own) return -kENODEV;  // (own: this process has not opened /dev/binder yet)
  return TheHub(false).NumberFor(b->process(), object, own->process());
}

FileRef NewBinderFor(int pid) { return std::make_shared<NearBinder>(TheHub(false), pid); }
FileRef NewRemoteBinder(RemoteLink link) { return std::make_shared<FarBinder>(std::move(link)); }

int64_t AnswerBinder(File* file, Packet& question, Packet* answer) {
  NearBinder* b = dynamic_cast<NearBinder*>(file);
  const int tid = question.Get<int>();
  const bool reads = question.Get<bool>();
  return b && question.good ? b->Ask(tid, question, reads, answer) : -kEINVAL;
}
