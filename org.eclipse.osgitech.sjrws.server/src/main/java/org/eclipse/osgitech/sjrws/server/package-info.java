/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
/**
 * Implementation shared by the bundles of SJRWS. It is exported for them only and is no API: it can change
 * with every release, whatever the version says.
 */
@Export(attribute = "x-internal:=true")
@Version("1.0.0")
package org.eclipse.osgitech.sjrws.server;

import org.osgi.annotation.bundle.Export;
import org.osgi.annotation.versioning.Version;
