"""Isolation, context, cancellation and shutdown without external services."""
import asyncio,contextvars,threading
from concurrent.futures import ThreadPoolExecutor
import pytest
from app.persona.memory_executor import run_chat_memory,start_chat_memory_executor,close_chat_memory_executor

async def wait_event(event):
 async with asyncio.timeout(2):
  while not event.is_set():await asyncio.sleep(.001)

def test_memory_runs_while_default_executor_is_busy_and_preserves_context():
 async def scenario():
  start_chat_memory_executor();loop=asyncio.get_running_loop();loop.set_default_executor(ThreadPoolExecutor(max_workers=1))
  entered=threading.Event();release=threading.Event();value=contextvars.ContextVar('request_context');value.set('request-a')
  def blocked():entered.set();release.wait(3)
  blocker=asyncio.create_task(asyncio.to_thread(blocked))
  try:
   await wait_event(entered)
   def work():
    initial=value.get();value.set('worker-only');return initial,threading.current_thread().name
   result=await asyncio.wait_for(run_chat_memory(work),1)
   assert result[0]=='request-a' and result[1].startswith('chat-memory')
   assert value.get()=='request-a' and not release.is_set()
  finally:
   release.set();await blocker;await close_chat_memory_executor()
 asyncio.run(scenario())

def test_queued_cancellation_does_not_execute_and_shutdown_joins_running_work():
 async def scenario():
  start_chat_memory_executor();entered=[threading.Event() for _ in range(4)];release=threading.Event();finished=[threading.Event() for _ in range(4)];unexpected=threading.Event()
  def blocked(i):
   entered[i].set()
   try:release.wait(3)
   finally:finished[i].set()
  busy=[asyncio.create_task(run_chat_memory(blocked,i)) for i in range(4)]
  close=None
  try:
   for event in entered:await wait_event(event)
   queued=asyncio.create_task(run_chat_memory(unexpected.set));await asyncio.sleep(.01);queued.cancel()
   with pytest.raises(asyncio.CancelledError):await queued
   close=asyncio.create_task(close_chat_memory_executor());await asyncio.sleep(.01)
   assert not close.done()
   with pytest.raises(RuntimeError):await run_chat_memory(lambda:None)
  finally:
   release.set();await asyncio.gather(*busy)
   if close:await close
   else:await close_chat_memory_executor()
  assert all(event.is_set() for event in finished) and not unexpected.is_set()
  start_chat_memory_executor()
  try:assert await run_chat_memory(lambda:42)==42
  finally:await close_chat_memory_executor()
 asyncio.run(scenario())
