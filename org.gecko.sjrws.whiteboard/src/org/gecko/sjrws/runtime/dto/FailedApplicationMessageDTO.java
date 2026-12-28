/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.runtime.dto;

import org.osgi.service.jakartars.runtime.dto.FailedApplicationDTO;

/** Explains the failure, the specification only defines a number for the reason. */
public class FailedApplicationMessageDTO extends FailedApplicationDTO {

	/** What is wrong, for a person. The text can change with each version. */
	public String message;
}
