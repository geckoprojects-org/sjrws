/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.common;

/** Counts who uses something, so that it is released only after the last one has finished. */
public final class Usage {

	private int uses;
	private Runnable release;

	/** @return false if it is retired and must not be used any more */
	public synchronized boolean enter() {
		if (release != null) {
			return false;
		}
		uses++;
		return true;
	}

	/** Must be called once for each successful {@link #enter()}. */
	public void leave() {
		Runnable action;
		synchronized (this) {
			uses--;
			action = uses == 0 ? release : null;
		}
		if (action != null) {
			action.run();
		}
	}

	/** @param action runs once, as soon as nobody uses it any more. Without effect after the first call */
	public void retire(Runnable action) {
		synchronized (this) {
			if (release != null) {
				return;
			}
			release = action;
			if (uses > 0) {
				return;
			}
		}
		action.run();
	}
}
