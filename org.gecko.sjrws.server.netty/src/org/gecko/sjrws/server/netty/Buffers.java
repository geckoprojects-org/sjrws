/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.server.netty;

import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.PooledByteBufAllocator;

/**
 * The memory for what comes from the network and goes there, one for all servers. The default of Netty 4.2
 * gets new memory from the system for most large bodies and fills it with zeros, because virtual threads return
 * it, which took most of the time of an upload. This one keeps what is returned.
 */
final class Buffers {

	/** As many as there are I/O threads by default. */
	private static final int ARENAS = 2;
	private static final int PAGE_SIZE = 8 * 1024;
	/** Memory is taken from the system in pieces of 1 MB, a page times two to the power of this. Netty would take 4 MB. */
	private static final int MAX_ORDER = 7;

	static final ByteBufAllocator ALLOCATOR = new PooledByteBufAllocator(PooledByteBufAllocator.defaultPreferDirect(), ARENAS, ARENAS,
			PAGE_SIZE, MAX_ORDER, PooledByteBufAllocator.defaultSmallCacheSize(), PooledByteBufAllocator.defaultNormalCacheSize(), false);

	private Buffers() {
	}
}
