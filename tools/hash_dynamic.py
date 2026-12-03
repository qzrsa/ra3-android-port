#!/usr/bin/env python3
"""Dynamic analysis: launch ra3_1.12.game, breakpoint the FNV hash function
at 0x16e1e0, collect the strings it hashes + caller addresses.

From 64-bit Python debugging a 32-bit process: ReadProcessMemory/WriteProcessMemory
work with 32-bit addresses (truncated). WaitForDebugEvent loop handles exceptions.
"""
import ctypes
import ctypes.wintypes as wt
import struct
import subprocess
import sys
import time

kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

CREATE_SUSPENDED = 0x4
DEBUG_ONLY_THIS_PROCESS = 0x2
INFINITE = 0xFFFFFFFF

class STARTUPINFO(ctypes.Structure):
    _fields_ = [("cb", wt.DWORD), ("lpReserved", wt.LPSTR), ("lpDesktop", wt.LPSTR),
                ("lpTitle", wt.LPSTR), ("dwX", wt.DWORD), ("dwY", wt.DWORD),
                ("dwXSize", wt.DWORD), ("dwYSize", wt.DWORD), ("dwXCountChars", wt.DWORD),
                ("dwYCountChars", wt.DWORD), ("dwFillAttribute", wt.DWORD),
                ("dwFlags", wt.DWORD), ("wShowWindow", wt.WORD), ("cbReserved2", wt.WORD),
                ("lpReserved2", wt.LPVOID), ("hStdInput", wt.HANDLE),
                ("hStdOutput", wt.HANDLE), ("hStdError", wt.HANDLE)]

class PROCESS_INFORMATION(ctypes.Structure):
    _fields_ = [("hProcess", wt.HANDLE), ("hThread", wt.HANDLE),
                ("dwProcessId", wt.DWORD), ("dwThreadId", wt.DWORD)]

class DEBUG_EVENT(ctypes.Structure):
    # 64-bit layout (host is 64-bit; debuggee is 32-bit/WoW64)
    # dwDebugEventCode(4) dwProcessId(4) dwThreadId(4) pad(4) then union
    # Exception union: ExceptionCode@16, ExceptionFlags@20,
    # ExceptionRecord@24(8), ExceptionAddress@32(8)
    _fields_ = [("dwDebugEventCode", wt.DWORD), ("dwProcessId", wt.DWORD),
                ("dwThreadId", wt.DWORD), ("pad", wt.DWORD),
                ("ExceptionCode", wt.DWORD), ("pad2", wt.DWORD),
                ("pad3", ctypes.c_uint64), ("ExceptionAddress", wt.DWORD),
                ("pad4", wt.DWORD)]

GAME = r"D:\Command and Conquer Red Alert 3\Data\ra3_1.12.game"
HASH_FUNC = 0x16E1E0
MAX_HITS = int(sys.argv[1]) if len(sys.argv) > 1 else 200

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

def main():
    si = STARTUPINFO()
    si.cb = ctypes.sizeof(STARTUPINFO)
    pi = PROCESS_INFORMATION()
    ok = kernel32.CreateProcessW(GAME, None, None, None, False,
                                  CREATE_SUSPENDED | DEBUG_ONLY_THIS_PROCESS,
                                  None, None, ctypes.byref(si), ctypes.byref(pi))
    if not ok:
        print("CreateProcess failed:", ctypes.get_last_error())
        return
    print(f"launched pid={pi.dwProcessId} suspended")

    # wait for initial break (EXCEPTION_BREAKPOINT from loader)
    ev = DEBUG_EVENT()
    started = False
    n = 0
    while kernel32.WaitForDebugEvent(ctypes.byref(ev), 5000):
        n += 1
        print(f"event {n}: code={ev.dwDebugEventCode} pid={ev.dwProcessId}")
        if ev.dwDebugEventCode == 3:  # CREATE_PROCESS
            started = True
        if ev.dwDebugEventCode == 2:  # EXCEPTION
            break
        if n > 20:
            break
        kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
    if not started:
        print("no create event; abort")
        kernel32.TerminateProcess(pi.hProcess, 1)
        return

    # set INT3 at hash function
    orig = read_mem(pi.hProcess, HASH_FUNC, 1)
    print(f"byte at {HASH_FUNC:#x}: {orig.hex() if orig else 'READ FAIL'}")
    if orig and orig[0] not in (0xCC,):
        write_mem(pi.hProcess, HASH_FUNC, b"\xCC")

    hits = []
    stuck = 0
    while len(hits) < MAX_HITS and stuck < 600:
        if not kernel32.WaitForDebugEvent(ctypes.byref(ev), 2000):
            stuck += 1
            continue
        stuck = 0
        code = ev.dwDebugEventCode
        if code == 2:  # EXCEPTION
            code_ = ev.ExceptionCode
            eaddr = ev.ExceptionAddress
            if code_ == 0x80000003 and eaddr == HASH_FUNC:
                # i386 CONTEXT: ContextFlags@0, EFlags@0xC0, Esp@0xC4
                class CONTEXT(ctypes.Structure):
                    _fields_ = [("ContextFlags", wt.DWORD), ("pad0", wt.BYTE * 0xBC),
                               ("EFlags", wt.DWORD), ("Esp", wt.DWORD),
                               ("SegSs", wt.DWORD)]
                # total size 0xCC; EFlags@0xC0 Esp@0xC4 SegSs@0xC8
                ctx = CONTEXT()
                ctx.ContextFlags = 0x10001  # CONTEXT_CONTROL (i386)
                kernel32.GetThreadContext(pi.hThread, ctypes.byref(ctx))
                esp_val = ctx.Esp
                # stdcall: [esp]=retaddr, [esp+4]=arg(char**)
                argp = read_mem(pi.hProcess, esp_val + 4, 4)
                s = None
                if argp:
                    sp = struct.unpack("<I", argp)[0]
                    sraw = read_mem(pi.hProcess, sp, 64)
                    if sraw:
                        end = sraw.find(b"\0")
                        if end >= 0:
                            s = sraw[:end].decode("latin1")
                ra = read_mem(pi.hProcess, esp_val, 4)
                caller = struct.unpack("<I", ra)[0] if ra else None
                hits.append((s, caller))
                print(f"HASH {s!r} caller={caller:#x}" if s else f"HASH <unreadable> caller={caller:#x}")
                # restore original byte, set TF to single-step past
                write_mem(pi.hProcess, HASH_FUNC, orig)
                ctx.EFlags |= 0x100  # trap flag
                kernel32.SetThreadContext(pi.hThread, ctypes.byref(ctx))
                kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)  # DBG_CONTINUE
                # single-step until EIP leaves the function
                armed = False
                steps = 0
                while not armed and steps < 50:
                    if not kernel32.WaitForDebugEvent(ctypes.byref(ev), 2000):
                        break
                    steps += 1
                    if ev.dwDebugEventCode == 2 and ev.ExceptionCode == 0x80000004:
                        ctx2 = CONTEXT()
                        ctx2.ContextFlags = 0x10001
                        kernel32.GetThreadContext(pi.hThread, ctypes.byref(ctx2))
                        if ctx2.Esp != esp_val or steps > 40:  # heuristic: ret happened
                            armed = True
                    kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
                write_mem(pi.hProcess, HASH_FUNC, b"\xCC")
            else:
                kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)
        elif code == 4:  # EXIT_PROCESS
            print("process exited")
            break
        else:
            kernel32.ContinueDebugEvent(ev.dwProcessId, ev.dwThreadId, 0)

    print(f"\ntotal hits: {len(hits)}")
    with open("fnv_hits.txt", "w") as f:
        for s, c in hits:
            f.write(f"{c:#x}\t{s}\n")
    kernel32.TerminateProcess(pi.hProcess, 1)
    kernel32.CloseHandle(pi.hProcess)
    kernel32.CloseHandle(pi.hThread)

if __name__ == "__main__":
    main()
