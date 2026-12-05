"""Windows console input that can emit one idle turn without disturbing drafts."""
import asyncio
import sys
import unicodedata

async def console_line(read_key, write, on_idle, *, idle_seconds=60, clock=None, sleep=asyncio.sleep):
    now = clock or asyncio.get_running_loop().time
    last_key = now()
    sent_idle = False
    buffer = []
    write("나: ")
    while True:
        key = read_key()
        if key is not None:
            last_key = now()
            if key in ("\r", "\n"):
                write("\n")
                return "".join(buffer)
            if key in ("\x03",):
                raise KeyboardInterrupt
            if key in ("\x04", "\x1a"):
                raise EOFError
            if key == "\b":
                if buffer:
                    removed = buffer.pop()
                    width = 2 if unicodedata.east_asian_width(removed) in ("W", "F") else 1
                    write("\b \b" * width)
            elif key.isprintable():
                buffer.append(key)
                write(key)
        elif not buffer and not sent_idle and idle_seconds > 0 and now() - last_key >= idle_seconds:
            write("\n")
            await on_idle()
            sent_idle = True
            write("나: ")
        await sleep(0.05)

async def read_line(on_idle, *, idle_seconds=60):
    if sys.platform != "win32" or not sys.stdin.isatty():
        return input("나: ")
    import msvcrt
    def key():
        if not msvcrt.kbhit():
            return None
        value = msvcrt.getwch()
        if value in ("\x00", "\xe0"):
            msvcrt.getwch()
            return None
        if 0xD800 <= ord(value) <= 0xDBFF:
            other = msvcrt.getwch()
            value = (value + other).encode("utf-16-le", errors="surrogatepass").decode("utf-16-le", errors="replace")
        return value
    awaitable = console_line(key, lambda value: print(value, end="", flush=True),
                             on_idle, idle_seconds=idle_seconds)
    return await awaitable
