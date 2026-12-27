/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Hands the entity of a request from the thread which writes it to the transport which sends it. Holds
 * a few kilobytes at most, the writer waits until they are sent. Any thread can read: the transports read
 * with changing threads, which the pipe of the JDK takes for a writer that has died.
 * <p>
 * No wait has a time limit of its own. Each one ends when the other side finishes or closes, which the
 * client does when the request fails, runs into its timeout or the response is read, or when the thread
 * is interrupted, which closing the client does.
 */
final class BodyPipe {

	private static final int SIZE = 8 * 1024;

	private final ReentrantLock lock = new ReentrantLock();
	private final Condition changed = lock.newCondition();
	/** Everything here is guarded by the lock. */
	private final byte[] buffer = new byte[SIZE];
	private int start;
	private int count;
	private boolean begun;
	private boolean finished;
	private boolean closed;
	private IOException failure;
	private Future<?> writer;

	private final InputStream in = new InputStream() {

		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			return BodyPipe.this.read(bytes, offset, length);
		}

		@Override
		public int available() {
			lock.lock();
			try {
				return count;
			} finally {
				lock.unlock();
			}
		}

		@Override
		public void close() {
			BodyPipe.this.close();
		}
	};

	private final OutputStream out = new OutputStream() {

		@Override
		public void write(int b) throws IOException {
			write(new byte[] { (byte) b }, 0, 1);
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			BodyPipe.this.write(bytes, offset, length);
		}
	};

	/** The end which the transport reads. Closing it makes the writer fail and interrupts it. */
	InputStream in() {
		return in;
	}

	/** The end for the writer. Closing it means nothing, see {@link #finish(IOException)}. */
	OutputStream out() {
		return out;
	}

	/** @param task is cancelled when the reader does not want the rest */
	void writer(Future<?> task) {
		lock.lock();
		try {
			writer = task;
			if (closed) {
				task.cancel(true);
			}
		} finally {
			lock.unlock();
		}
	}

	private void await() throws IOException {
		try {
			changed.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new InterruptedIOException("Interrupted while the entity of the request was transferred");
		}
	}

	private void write(byte[] bytes, int offset, int length) throws IOException {
		Objects.checkFromIndexSize(offset, length, bytes.length);
		lock.lock();
		try {
			begun = true;
			int rest = length;
			while (rest > 0) {
				if (closed) {
					throw new IOException("The request ended before its entity was sent completely, the rest is not needed");
				}
				if (count == SIZE) {
					await();
					continue;
				}
				int end = (start + count) % SIZE;
				int n = Math.min(rest, Math.min(SIZE - count, SIZE - end));
				System.arraycopy(bytes, offset + length - rest, buffer, end, n);
				count += n;
				rest -= n;
				changed.signalAll();
			}
		} finally {
			lock.unlock();
		}
	}

	private int read(byte[] bytes, int offset, int length) throws IOException {
		Objects.checkFromIndexSize(offset, length, bytes.length);
		if (length == 0) {
			return 0;
		}
		lock.lock();
		try {
			while (count == 0) {
				if (closed) {
					throw new IOException("The entity of the request is closed");
				}
				if (failure != null) {
					// otherwise the part which was written would look like the whole
					throw new IOException("The entity of the request could not be written", failure);
				}
				if (finished) {
					return -1;
				}
				await();
			}
			int n = Math.min(length, Math.min(count, SIZE - start));
			System.arraycopy(buffer, start, bytes, offset, n);
			start = (start + n) % SIZE;
			count -= n;
			changed.signalAll();
			return n;
		} finally {
			lock.unlock();
		}
	}

	/** Called by the writer when it is done. @param cause why the entity is not complete, or {@code null} */
	void finish(IOException cause) {
		lock.lock();
		try {
			finished = true;
			failure = cause;
			changed.signalAll();
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Waits for the first byte or the end. The headers of the request are complete then, as a writer can
	 * only change them before it writes.
	 */
	void awaitStart() throws InterruptedException {
		lock.lockInterruptibly();
		try {
			while (!begun && !finished) {
				changed.await();
			}
		} finally {
			lock.unlock();
		}
	}

	void close() {
		Future<?> task;
		lock.lock();
		try {
			closed = true;
			count = 0;
			task = finished ? null : writer;
			changed.signalAll();
		} finally {
			lock.unlock();
		}
		if (task != null) {
			// it may wait for the application, for example in a stream that is the entity
			task.cancel(true);
		}
	}
}
