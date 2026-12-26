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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.Reader;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;

import org.eclipse.osgitech.sjrws.client.transport.TransportRequest;
import org.eclipse.osgitech.sjrws.client.transport.TransportResponse;
import org.eclipse.osgitech.sjrws.common.Config;
import org.eclipse.osgitech.sjrws.common.ContextLookup;
import org.eclipse.osgitech.sjrws.common.HeaderUtil;
import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MessageBodies;
import org.eclipse.osgitech.sjrws.common.MessageHeaders;
import org.eclipse.osgitech.sjrws.common.ResponseImpl;
import org.eclipse.osgitech.sjrws.common.StatusLine;
import org.eclipse.osgitech.sjrws.common.Types;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotAcceptableException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.RedirectionException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.ClientRequestFilter;
import jakarta.ws.rs.client.ClientResponseFilter;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.InvocationCallback;
import jakarta.ws.rs.client.ResponseProcessingException;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status.Family;
import jakarta.ws.rs.core.StreamingOutput;

/** A prepared request. */
final class InvocationImpl implements Invocation {

	/** Headers which the HTTP client sets itself. */
	private static final Set<String> MANAGED = Set.of("connection", "content-length", "expect", "host", "upgrade",
			"transfer-encoding");
	private static final String COOKIE = "Cookie";
	private static final String USER_AGENT = "User-Agent";

	private final ClientImpl client;
	private final Config config;
	private final URI uri;
	private final String method;
	private final Headers<Object> headers;
	private final Entity<?> entity;
	private final Map<String, Object> properties;

	InvocationImpl(ClientImpl client, Config config, URI uri, String method, Headers<Object> headers, Entity<?> entity,
			Map<String, Object> properties) {
		this.client = client;
		this.config = config;
		this.uri = uri;
		this.method = method;
		this.headers = headers;
		this.entity = entity;
		this.properties = properties;
	}

	@Override
	public Invocation property(String name, Object value) {
		properties.put(name, value);
		return this;
	}

	@Override
	public Response invoke() {
		return invoke(false);
	}

	/** @param endless whether the response is an event stream, which can be silent for any time */
	Response invoke(boolean endless) {
		Headers<Object> copy = new Headers<>();
		headers.forEach(copy::addAll);
		return client.with(config,
				runtime -> exchange(runtime, new ClientRequest(client, runtime, uri, method, copy, entity, properties), endless));
	}

	private Response exchange(ClientRuntime runtime, ClientRequest request, boolean endless) {
		try {
			for (ClientRequestFilter filter : runtime.requestFilters()) {
				filter.filter(request);
				if (request.abortResponse() != null) {
					break;
				}
			}
			ResponseImpl response = request.abortResponse() == null ? send(runtime, request, endless) : aborted(runtime, request);
			ClientResponse context = new ClientResponse(response);
			try {
				for (ClientResponseFilter filter : runtime.responseFilters()) {
					filter.filter(request, context);
				}
			} catch (IOException | RuntimeException e) {
				response.close();
				throw e instanceof ResponseProcessingException r ? r : new ResponseProcessingException(response, e);
			}
			return response;
		} catch (ProcessingException e) {
			throw e;
		} catch (IOException | RuntimeException e) {
			throw new ProcessingException(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new ProcessingException(e);
		}
	}

	/** The response of a filter as if it were received, so that the entity can be read as any type. */
	private ResponseImpl aborted(ClientRuntime runtime, ClientRequest request) throws IOException {
		ResponseImpl given = ResponseImpl.of(request.abortResponse());
		Headers<Object> copy = new Headers<>();
		given.getMetadata().forEach(copy::addAll);
		byte[] content = {};
		Object value = given.getEntity();
		if (value != null) {
			MediaType type = given.getMediaType();
			if (type == null) {
				List<MediaType> producible = runtime.providers().producible(value.getClass(), given.getEntityType(),
						given.getEntityAnnotations());
				type = producible.isEmpty() || producible.get(0).isWildcardType() ? MediaType.APPLICATION_OCTET_STREAM_TYPE
						: producible.get(0);
				copy.putSingle(HttpHeaders.CONTENT_TYPE, type);
			}
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			MessageBodies.write(runtime.providers(), List.of(), value, value.getClass(), given.getEntityType(),
					given.getEntityAnnotations(), type, copy, out, request.properties());
			content = out.toByteArray();
		}
		return response(request, given.getStatusInfo(), copy, new ByteArrayInputStream(content));
	}

	private ResponseImpl send(ClientRuntime runtime, ClientRequest request, boolean endless) throws IOException, InterruptedException {
		Body body = body(runtime, request);
		Headers<String> sent = new Headers<>();
		request.getStringHeaders().forEach((name, values) -> {
			if (name.equalsIgnoreCase(COOKIE)) {
				sent.putSingle(name, HeaderUtil.checked(String.join("; ", values)));
			} else if (!MANAGED.contains(name.toLowerCase(Locale.ROOT))) {
				values.forEach(v -> sent.add(name, HeaderUtil.checked(v)));
			}
		});
		if (!sent.containsKey(USER_AGENT)) {
			// the default of a transport could disclose the exact versions
			sent.putSingle(USER_AGENT, "sjrws");
		}
		TransportResponse response = client.connector()
				.send(new TransportRequest(request.getMethod(), request.getUri(), sent, body.content(), body.length()));
		InputStream content = endless || client.readTimeout().isZero() ? response.body()
				: new TimeoutInputStream(response.body(), client.readTimeout());
		return response(request, StatusLine.of(response.status()), headers(response.headers()), content);
	}

	private static Headers<Object> headers(Map<String, List<String>> received) {
		Headers<Object> result = new Headers<>();
		received.forEach((name, values) -> {
			if (!name.startsWith(":")) {
				result.addAll(canonical(name), List.copyOf(values));
			}
		});
		return result;
	}

	/** HTTP/2 and some transports convert the names to lower case, but some applications compare them. */
	private static String canonical(String name) {
		if (name.equalsIgnoreCase(HttpHeaders.ETAG)) {
			return HttpHeaders.ETAG;
		} else if (name.equalsIgnoreCase(HttpHeaders.WWW_AUTHENTICATE)) {
			return HttpHeaders.WWW_AUTHENTICATE;
		}
		char[] chars = name.toCharArray();
		for (int i = 0; i < chars.length; i++) {
			if (i == 0 || chars[i - 1] == '-') {
				chars[i] = Character.toUpperCase(chars[i]);
			}
		}
		return new String(chars);
	}

	private ResponseImpl response(ClientRequest request, Response.StatusType status, Headers<Object> received,
			InputStream content) {
		return new ResponseImpl(status, received, content, (type, genericType, annotations, in) -> {
			MediaType mediaType = MessageHeaders.mediaType(received);
			// this can be much later than the request, so extensions may have been replaced in the meantime
			return client.<Object, IOException>with(config, runtime -> MessageBodies.read(runtime.providers(),
					runtime.readerInterceptors(), type, genericType, annotations,
					mediaType == null ? MediaType.APPLICATION_OCTET_STREAM_TYPE : mediaType,
					Headers.copyOf(Headers.toStrings(received)), in, request.properties()));
		});
	}

	/** The content is {@code null} if there is no body, the length is -1 if it is not known. */
	private record Body(InputStream content, long length) {
	}

	private Body body(ClientRuntime runtime, ClientRequest request) throws IOException, InterruptedException {
		Object value = request.getEntity();
		if (value == null) {
			return new Body(null, 0);
		}
		if (!(value instanceof InputStream || value instanceof StreamingOutput || value instanceof File || value instanceof Path
				|| value instanceof Reader)) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			write(runtime, request, out);
			return new Body(new ByteArrayInputStream(out.toByteArray()), out.size());
		}
		// entities of any size: another thread writes them while they are sent
		PipedInputStream in = new PipedInputStream(8 * 1024);
		PipedOutputStream pipe = new PipedOutputStream(in);
		CountDownLatch started = new CountDownLatch(1);
		IOException[] failure = new IOException[1];
		Future<?> writer = client.executor().submit(() -> {
			try (OutputStream out = new SignallingStream(pipe, started)) {
				ScopedValue.where(ContextLookup.CURRENT, runtime).<Void, IOException>call(() -> {
					write(runtime, request, out);
					return null;
				});
			} catch (IOException | RuntimeException e) {
				failure[0] = e instanceof IOException io ? io : new IOException(e);
			} finally {
				started.countDown();
			}
		});
		// the headers are complete when the first byte is written
		started.await();
		return new Body(new FailingStream(in, writer, failure), -1);
	}

	private static final class SignallingStream extends OutputStream {

		private final OutputStream out;
		private final CountDownLatch started;

		SignallingStream(OutputStream out, CountDownLatch started) {
			this.out = out;
			this.started = started;
		}

		@Override
		public void write(int b) throws IOException {
			started.countDown();
			out.write(b);
		}

		@Override
		public void write(byte[] bytes, int offset, int length) throws IOException {
			started.countDown();
			out.write(bytes, offset, length);
		}

		@Override
		public void flush() throws IOException {
			out.flush();
		}

		@Override
		public void close() throws IOException {
			out.close();
		}
	}

	/** Reports a failure of the writer at the end of the stream, otherwise a part would look complete. */
	private static final class FailingStream extends InputStream {

		private final InputStream in;
		private final Future<?> writer;
		private final IOException[] failure;

		FailingStream(InputStream in, Future<?> writer, IOException[] failure) {
			this.in = in;
			this.writer = writer;
			this.failure = failure;
		}

		private int check(int n) throws IOException {
			if (n < 0) {
				try {
					writer.get();
				} catch (Exception e) {
					throw new IOException(e);
				}
				if (failure[0] != null) {
					throw failure[0];
				}
			}
			return n;
		}

		@Override
		public int read() throws IOException {
			return check(in.read());
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			return check(in.read(buffer, offset, length));
		}

		@Override
		public void close() throws IOException {
			in.close();
			writer.cancel(true);
		}
	}

	private void write(ClientRuntime runtime, ClientRequest request, OutputStream out) throws IOException {
		MediaType type = request.getMediaType();
		if (type == null) {
			type = MediaType.APPLICATION_OCTET_STREAM_TYPE;
			request.getHeaders().putSingle(HttpHeaders.CONTENT_TYPE, type);
		}
		request.target(out);
		OutputStream stream = request.getEntityStream();
		MessageBodies.write(runtime.providers(), runtime.writerInterceptors(), request.getEntity(), request.getEntityClass(),
				request.getEntityType(), request.getEntityAnnotations(), type, request.getHeaders(), stream,
				request.properties());
		stream.close();
	}

	@Override
	public <T> T invoke(Class<T> type) {
		return invoke(new GenericType<T>(type));
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T invoke(GenericType<T> type) {
		Response response = invoke();
		if (type.getRawType() == Response.class) {
			return (T) response;
		}
		if (response.getStatusInfo().getFamily() == Family.SUCCESSFUL) {
			return response.readEntity(type);
		}
		// the exception can be kept for a long time, so do not keep the connection with it
		response.bufferEntity();
		throw exception(response);
	}

	static WebApplicationException exception(Response response) {
		return switch (response.getStatus()) {
		case 400 -> new BadRequestException(response);
		case 401 -> new NotAuthorizedException(response);
		case 403 -> new ForbiddenException(response);
		case 404 -> new NotFoundException(response);
		case 405 -> new NotAllowedException(response);
		case 406 -> new NotAcceptableException(response);
		case 415 -> new NotSupportedException(response);
		case 500 -> new InternalServerErrorException(response);
		case 503 -> new ServiceUnavailableException(response);
		default -> switch (response.getStatusInfo().getFamily()) {
		case REDIRECTION -> new RedirectionException(response);
		case CLIENT_ERROR -> new ClientErrorException(response);
		case SERVER_ERROR -> new ServerErrorException(response);
		default -> new WebApplicationException(response);
		};
		};
	}

	@Override
	public Future<Response> submit() {
		return client.executor().submit(() -> invoke());
	}

	@Override
	public <T> Future<T> submit(Class<T> type) {
		return client.executor().submit(() -> invoke(type));
	}

	@Override
	public <T> Future<T> submit(GenericType<T> type) {
		return client.executor().submit(() -> invoke(type));
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> Future<T> submit(InvocationCallback<T> callback) {
		GenericType<T> type = (GenericType<T>) new GenericType<>(
				Types.argumentOf(callback.getClass(), InvocationCallback.class));
		return client.executor().submit(() -> Invoker.call(callback, () -> invoke(type)));
	}
}
