"""Deployment-owned entry point. Preserve the application's cleanup and retry loop.

The original loop calls its global run_once; limit each cycle to one committed
job so SIGTERM never claims a second job. No cancellation of the in-flight job.
"""
import asyncio
import logging
import signal


async def serve(jobs):
    stop = asyncio.Event()
    original = jobs.run_once

    async def one_job(connection, **kwargs):
        if stop.is_set():
            return 0
        kwargs['max_jobs'] = 1
        return await original(connection, **kwargs)

    jobs.run_once = one_job
    loop = asyncio.get_running_loop()
    for signum in (signal.SIGTERM, signal.SIGINT):
        loop.add_signal_handler(signum, stop.set)
    try:
        await jobs.run_worker_loop(stop)
    finally:
        jobs.run_once = original


if __name__ == '__main__':
    import sys
    from pathlib import Path
    # This entry point is mounted outside the image's WORKDIR. Match python -m
    # by resolving the application package from the preserved working directory.
    sys.path.insert(0, str(Path.cwd()))
    from app.memory import jobs
    logging.basicConfig(level=logging.INFO)
    asyncio.run(serve(jobs))
