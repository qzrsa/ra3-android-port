#!/usr/bin/env python3
"""Debug RA3.exe (launcher), follow child processes, find the one whose
image is ra3_1.12.game, breakpoint its FNV hash function, collect hashed strings.
"""
import ctypes
import ctypes.wintypes as wt
import struct
import sys
import time

kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
kernel32.WaitForDebugEvent.restype = wt.BOOL
kernel32.ContinueDebugEvent.restype = wt.BOOL
kernel32.CreateProcessW.restype = wt.BOOL

DEBUG_PROCESS = 0x1
HASH_FUNC = 0x16E1E0
MAX_HITS = int(sys.argv[1]) if len(sys.argv) > 1 else 100

class DEBUG_EVENT(ctypes.Structure):
    _fields_ = [("dwDebugEventCode", wt.DWORD), ("dwProcessId", wt.DWORD),
                ("dwThreadId", wt.DWORD), ("pad", wt.DWORD),
                ("ExceptionCode", wt.DWORD), ("pad2", wt.DWORD),
                ("pad3", ctypes.c_uint64), ("ExceptionAddress", wt.DWORD),
                ("pad4", wt.DWORD)]

class STARTUPINFO(ctypes.Structure):
    _fields_ = [("cb", wt.DWORD)] + [("x", wt.BYTE * 60)] + \
               [("hStdInput", wt.HANDLE), ("hStdOutput", wt.HANDLE), ("hStdError", wt.HANDLE)]

class PROCESS_INFORMATION(ctypes.Structure):
    _fields_ = [("hProcess", wt.HANDLE), ("hThread", wt.HANDLE),
                ("dwProcessId", wt.DWORD), ("dwThreadId", wt.DWORD)]

class CONTEXT(ctypes.Structure):
    # i386: ContextFlags@0, EFlags@0xC0, Esp@0xC4, SegSs@0xC8 (size 0xCC)
    _fields_ = [("ContextFlags", wt.DWORD), ("pad0", wt.BYTE * 0xBC),
                ("EFlags", wt.DWORD), ("Esp", wt.DWORD), ("SegSs", wt.DWORD)]

def read_mem(h, addr, size):
    buf = ctypes.create_string_buffer(size)
    got = ctypes.c_size_t(0)
    ok = kernel32.ReadProcessMemory(h, ctypes.c_void_p(addr), buf, size, ctypes.byref(got))
    if not ok or got.value != size:
        return None
    return buf.raw

def write_mem(h, addr, data):
    wrote = ctypes.c_size_t(0)
    ok = kernel32.WriteProcessMemory(h, ctypes.c_void_p(addr), data, len(data), ctypes.byref(wrote))
    return ok and wrote.value == len(data)

def module_base(h):
    # PEB via NtQueryInformationProcess is complex; instead scan for the
    # MZ header of ra3_1.12.game in the process memory
    addr = 0x10000
    found = None
    while addr < 0x7F000000 and found is None:
        raw = read_mem(h, addr, 2)
        if raw == b"MZ":
            # verify PE at e_lfanew
            lf = read_mem(h, addr + 0x3C, 4)
            if lf:
                e = struct.unpack("<I", lf)[0]
                pe = read_mem(h, addr + e, 4)
                if pe == b"PE\0\0":
                    found = addr
                    break
        addr += 0x1000
    return found

TARGET_IMG = None
bp_pid = None
bp_thread = None
orig_byte = None
hits = []

def arm_bp(h):
    global orig_byte
    orig = read_mem(h, HASH_FUNC, 1)
    if orig and orig[0] != 0xCC:
        write_mem(h, HASH_FUNC, b"\xCC")
        return orig
    return None

ev = DEBUG_EVENT()
si = STARTUPINFO()
si.cb = ctypes.sizeof(STARTUPINFO)
pi = PROCESS_INFORMATION()

ok = kernel32.CreateProcessW(r"D:\Command and Conquer Red Alert 3\RA3.exe", None, None, None,
                             False, DEBUG_PROCESS, None,
                             r"D:\Command and Conquer Red Alert 3",
                             ctypes.byref(si), ctypes.byref(pi))
if not ok:
    print("create failed:", ctypes.get_last_error())
    sys.exit(1)
print(f"RA3.exe pid={pi.dwProcessId}")

t0 = time.time()
armed = False
while time.time() - t0 < 240:
    if not kernel32.WaitForDebugEvent(ctypes.byref(ev), 2000):
        if ctypes.get_last_error() == 121:
            continue
        break
    code = ev.dwDebugEventCode
    if code == 3:  # CREATE_PROCESS
        # check if this child is our game: read its PEB->ImageBaseName via
        # cheap heuristic — check MZ at likely bases and compare size
        h = kernel32.OpenProcess(0x1F0FFF, False, ev.dwProcessId)
        if h:
            base = module_base(h)
            if base:
                # check debug directory name? simpler: check a few bytes of .rdata
                # compare with ra3_1.12.game file
                import hashlib
                f = open(r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game", "rb").read()
                probe = read_mem(h, base + 0x7c7000 - 0x1000 if False else base + 0x1000, 16)
                # compare text section bytes
                probe2 = read_mem(h, base + 0x1000, 64)
                fileprobe = f[0x1000:0x1040]
                if probe2 == fileprobe:
                    print(f"child pid={ev.dwProcessId} is ra3_1.12.game base={base:#x}")
                    global bp_pid, bp_thread
                    bp_pid = ev.dwProcessId
                    bp_thread = ev.dwThreadId
                    orig_byte = arm_bp(h)
                    print("breakpoint armed")
            kernel32.CloseHandle(h)
    elif code == 2 and ev.ExceptionCode == 0x80000003 and ev.dwProcessId == bp_pid and armed is False:
        pass
    elif code == 2 and ev.ExceptionCode == 0x80000003 and ev.dwProcessId == bp_pid:
        # breakpoint hit
        h = kernel32.OpenProcess(0x1F0FFF, False, bp_pid)
        ctx = CONTEXT()
        ctx.ContextFlags = 0x10001
        kernel32.GetThreadContext(bp_thread_holder[0], ctypes.byref(ctx)) if False else None
        # get thread handle for this tid
        tid = ev.dwThreadId
        th = kernel32.OpenThread(0x1F0FFF, False, tid)
        ctx = CONTEXT()
        ctx.ContextFlags = 0x10001
        kernel32.GetThreadContext(th, ctypes.byref(ctx))
        esp = ctx.Esp
        argp = read_mem(h, esp + 4, 4)
        s = None
        if argp:
            sp = struct.unpack("<I", argp)[0]
            sraw = read_mem(h, sp, 64)
            if sraw:
                end = sraw.find(b"\0")
                if end >= 0:
                    s = sraw[:end].decode("latin1")
        ra = read_mem(h, esp, 4)
        caller = struct.unpack("<I", ra)[0] if ra else None
        hits.append((s, caller, tid))
        print(f"HASH {s!r} caller={caller:#x} tid={tid}")
        # restore + single step
        write_mem(h, HASH_FUNC, orig_byte)
        ctx.EFlags |= 0x100
        kernel32.SetThreadContext(th, ctypes.byref(ctx))
        kernel32.CloseHandle(th)
        kernel32.ContinueDebugEvent(ev.dwProcessId, tid, 0)
        # wait for single-step past
        steps = 0
        while steps < 60:
            if not kernel32.WaitForDebugEvent(ctypes.byref(ev), 2000):
                break
            steps += 1
            if ev.dwDebugEventCode == 2 and ev.ExceptionCode == 0x80000004 and ev.dwProcessId == bp_pid:
                th = kernel32.OpenThread(0x1F0FFF, False, ev.dwThreadId)
                ctx2 = CONTEXT()
                ctx2.ContextFlags = 0x10001
                kernel32.GetThreadContext(th, ctypes.byref(ctx2))
                kernel32.CloseHandle(th)
                if ctx2.Esp != esp:
                    break
            kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
        h2 = kernel32.OpenProcess(0x1F0FFF, False, bp_pid)
        write_mem(h2, HASH_FUNC, b"\xCC")
        kernel32.CloseHandle(h2)
    elif code == 4:  # EXIT_PROCESS
        print(f"pid {ev.dwProcessId} exited")
        if ev.dwProcessId == bp_pid:
            break
    else:
        kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)

print(f"\ntotal hits: {len(hits)}")
with open("fnv_hits.txt", "w") as f:
    for s, c, t in hits:
        f.write(f"{c:#x}\t{s}\n")
kernel32.TerminateProcess(pi.hProcess, 1)
