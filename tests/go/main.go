// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0

// Go gives each of its threads a stack of two kilobytes, one next to the other.
// So anything that writes below the stack pointer, as Windows does when it
// reports a fault, breaks a neighbour.  Thousands of them call the system, wait
// and work here, while the garbage collector reads all their stacks.
package main

import (
	"fmt"
	"os"
	"runtime"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

var broken, calls atomic.Int64

// Keeps a pattern on its own stack while the system is called.
//
//go:noinline
func small(seed uint64, rounds int) uint64 {
	var mine [60]uint64
	for i := range mine {
		mine[i] = seed + uint64(i)*0x9E3779B97F4A7C15
	}
	pid := syscall.Getpid()
	for r := 0; r < rounds; r++ {
		if got, _, wrong := syscall.RawSyscall(syscall.SYS_GETPID, 0, 0, 0); wrong != 0 || int(got) != pid {
			broken.Add(1)
		}
		if got, _, wrong := syscall.Syscall6(syscall.SYS_GETPPID, 0, 0, 0, 0, 0, 0); wrong != 0 || got == ^uintptr(0) {
			broken.Add(1)
		}
		calls.Add(2)
		runtime.Gosched()
		for i := range mine {
			if mine[i] != seed+uint64(i)*0x9E3779B97F4A7C15 {
				broken.Add(1)
			}
		}
	}
	return mine[int(seed)%len(mine)]
}

func deep(n int) int {
	var room [16]int
	room[n%16] = n
	if n == 0 {
		return 0
	}
	return deep(n-1) + room[n%16]
}

type tree struct{ left, right *tree }

func grow(depth int) *tree {
	if depth == 0 {
		return &tree{}
	}
	return &tree{grow(depth - 1), grow(depth - 1)}
}

func (t *tree) count() int {
	if t == nil {
		return 0
	}
	return 1 + t.left.count() + t.right.count()
}

type part struct {
	name string
	of   *part
}

//go:noinline
func nothing(p *part, work int) (caught bool) {
	defer func() { caught = recover() != nil }()
	x := uint64(work + 1)
	for n := 0; n < 3000; n++ {
		x ^= x << 13
		x ^= x >> 7
		x ^= x << 17
	}
	return p.of.name == fmt.Sprint(x)
}

// A line that cannot be written is a mistake too, and not a silent one.
func say(what ...any) {
	if _, err := fmt.Println(what...); err != nil {
		fmt.Fprintln(os.Stderr, "cannot write", what, err)
		os.Exit(3)
	}
}

func main() {
	runtime.GOMAXPROCS(8)
	var all sync.WaitGroup
	stop := make(chan struct{})
	collected := make(chan struct{})
	go func() {
		defer close(collected)
		for {
			select {
			case <-stop:
				return
			default:
				runtime.GC()
			}
		}
	}()

	const many = 3000
	for i := 0; i < many; i++ {
		all.Add(1)
		go func() {
			defer all.Done()
			small(uint64(i)+1, 20)
			time.Sleep(time.Duration(i%7) * time.Millisecond)
			if deep(i%300) != (i%300)*(i%300+1)/2 {
				broken.Add(1)
			}
		}()
	}
	all.Wait()
	say("small stacks:", many, "threads,", calls.Load(), "calls,", broken.Load(), "wrong")

	// One after the other through a long chain of channels.
	first := make(chan int)
	last := first
	for i := 0; i < 2000; i++ {
		next := make(chan int)
		go func(in, out chan int) { out <- <-in + 1 }(last, next)
		last = next
	}
	first <- 0
	say("chain:", <-last)

	trees := make([]int, 8)
	for i := range trees {
		all.Add(1)
		go func() { defer all.Done(); trees[i] = grow(14).count() }()
	}
	all.Wait()
	say("trees:", trees)

	// Work without any call: the runtime stops it with signals.
	var turns atomic.Int64
	for i := 0; i < 16; i++ {
		all.Add(1)
		go func() {
			defer all.Done()
			x := uint64(i + 1)
			for n := 0; n < 30_000_000; n++ {
				x ^= x << 13
				x ^= x >> 7
				x ^= x << 17
			}
			if x != 0 {
				turns.Add(1)
			}
		}()
	}
	all.Wait()

	// A mistake that the program catches: the runtime makes it a panic of the thread, also of the first one,
	// while it stops the others that work with signals.
	var caught atomic.Int64
	for i := 0; i < 8; i++ {
		all.Add(1)
		go func() {
			defer all.Done()
			for n := 0; n < 2000; n++ {
				if nothing(nil, n) {
					caught.Add(1)
				}
			}
		}()
	}
	for n := 0; n < 2000; n++ {
		if nothing(nil, n) {
			caught.Add(1)
		}
	}
	all.Wait()
	say("caught:", caught.Load())
	close(stop)
	<-collected
	say("busy:", turns.Load())

	text, err := os.ReadFile("/system/etc/hosts")
	say("file:", len(text) > 0, err)
	say("wrong at the end:", broken.Load())
}
