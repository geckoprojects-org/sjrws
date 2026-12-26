/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.spi;

import java.util.concurrent.CompletionStage;

import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.core.Application;

/** Connects the parts of the RuntimeDelegate which need a server with the server bundle. */
public interface ServerProvider {

	<T> T createEndpoint(Application application, Class<T> endpointType);

	CompletionStage<SeBootstrap.Instance> bootstrap(Application application, SeBootstrap.Configuration configuration);

	CompletionStage<SeBootstrap.Instance> bootstrap(Class<? extends Application> application,
			SeBootstrap.Configuration configuration);
}
