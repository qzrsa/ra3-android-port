#!/usr/bin/env python3
"""Debug RA3.exe launcher; find child running ra3_1.12.game; breakpoint FNV
hash function; collect hashed strings + callers."""
import ctypes
import ctypes.wintypes as wt
import struct
import sys
import time

kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
for f in ("WaitForDebugEvent", "ContinueDebugEvent", "CreateProcessW",
          "OpenProcess", "OpenThread", "GetThreadContext", "SetThreadContext"):
    getattr(kernel32, f).restype = wt.BOOL if f != "OpenProcess" and f != "OpenThread" else wt.HANDLE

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
    _fields_ = [("ContextFlags", wt.DWORD), ("pad0", wt.BYTE * 0xBC),
                ("EFlags", wt.DWORD), ("Esp", wt.DWORD), ("SegSs", wt.DWORD)]

def read_mem(h, addr, size):
    buf = ctypes.create_string_buffer(size)
    got = ctypes.c_size_t(0)
    ok = kernel32.ReadProcessMemory(h, ctypes.c_void_p(addr), buf, size, ctypes.byref(got))
    return buf.raw if (ok and got.value == size) else None

def write_mem(h, addr, data):
    wrote = ctypes.c_size_t(0)
    ok = kernel32.WriteProcessMemory(h, ctypes.c_void_p(addr), data, len(data), ctypes.byref(wrote))
    return ok and wrote.value == len(data)

def is_game(h):
    """scan process memory for MZ+PE whose .text matches ra3_1.12.game"""
    f = open(r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game", "rb").read()
    probe = f[0x1000:0x1040]
    addr = 0x10000
    while addr < 0x60000000:
        head = read_mem(h, addr, 2)
        if head == b"MZ":
            lf = read_mem(h, addr + 0x3C, 4)
            if lf:
                e = struct.unpack("<I", lf)[0]
                if read_mem(h, addr + e, 4) == b"PE\0\0":
                    if read_mem(h, addr + 0x1000, 0x40) == probe:
                        return addr
        addr += 0x1000
    return None

si = STARTUPINFO(); si.cb = ctypes.sizeof(STARTUPINFO)
pi = PROCESS_INFORMATION()
ok = kernel32.CreateProcessW(r"D:\Command and Conquer Red Alert 3\RA3.exe", None, None, None,
                             False, 0x1, None, r"D:\Command and Conquer Red Alert 3",
                             ctypes.byref(si), ctypes.byref(pi))
if not ok:
    print("create failed:", ctypes.get_last_error()); sys.exit(1)
print(f"RA3.exe pid={pi.dwProcessId}")

bp_pid = None
orig_byte = None
hits = []
ev = DEBUG_EVENT()
t0 = time.time()

while time.time() - t0 < 300 and len(hits) < MAX_HITS:
    if not kernel32.WaitForDebugEvent(ctypes.byref(ev), 2000):
        continue
    code = ev.dwDebugEventCode
    if code == 3:  # CREATE_PROCESS
        if bp_pid is None:
            h = kernel32.OpenProcess(0x1F0FFF, False, ev.dwProcessId)
            if h:
                base = is_game(h)
                if base:
                    print(f"game child pid={ev.dwProcessId} base={base:#x}")
                    bp_pid = ev.dwProcessId
                    orig = read_mem(h, HASH_FUNC, 1)
                    if orig and orig[0] != 0xCC:
                        write_mem(h, HASH_FUNC, b"\xCC")
                        orig_byte = orig
                kernel32.CloseHandle(h)
        kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
    elif code == 2 and ev.ExceptionCode == 0x80000003 and ev.dwProcessId == bp_pid:
        h = kernel32.OpenProcess(0x1F0FFF, False, bp_pid)
        th = kernel32.OpenThread(0x1F0FFF, False, ev.dwThreadId)
        ctx = CONTEXT(); ctx.ContextFlags = 0x10001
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
        hits.append((s, caller))
        print(f"HASH {s!r} caller={caller:#x}")
        write_mem(h, HASH_FUNC, orig_byte)
        ctx.EFlags |= 0x100
        kernel32.SetThreadContext(th, ctypes.byref(ctx))
        kernel32.CloseHandle(th)
        kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
        # single-step until esp changes (function returned)
        steps = 0
        while steps < 80:
            if not kernel32.WaitForDebugEvent(ctypes.byref(ev), 2000):
                break
            steps += 1
            if ev.dwDebugEventCode == 2 and ev.ExceptionCode == 0x80000004 and ev.dwProcessId == bp_pid:
                th = kernel32.OpenThread(0x1F0FFF, False, ev.dwThreadId)
                ctx2 = CONTEXT(); ctx2.ContextFlags = 0x10001
                kernel32.GetThreadContext(th, ctypes.byref(ctx2))
                kernel32.CloseHandle(th)
                if ctx2.Esp != esp:
                    break
            kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
        h2 = kernel32.OpenProcess(0x1F0FFF, False, bp_pid)
        write_mem(h2, HASH_FUNC, b"\xCC")
        kernel32.CloseHandle(h2)
    elif code == 4:
        print(f"pid {ev.dwProcessId} exited")
        if ev.dwProcessId == bp_pid:
            break
    else:
        kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)

print(f"\ntotal hits: {len(hits)}")
with open("fnv_hits.txt", "w") as f:
    for s, c in hits:
        f.write(f"{c:#x}\t{s}\n")
kernel32.TerminateProcess(pi.hProcess, 1)
