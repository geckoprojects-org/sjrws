/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.client;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

import org.gecko.sjrws.client.ClientImpl.Lease;
import org.gecko.sjrws.client.transport.ClientTransport.Connector;
import org.gecko.sjrws.client.transport.TransportRequest;
import org.gecko.sjrws.client.transport.TransportResponse;
import org.gecko.sjrws.common.Config;
import org.gecko.sjrws.common.ContextLookup;
import org.gecko.sjrws.common.HeaderUtil;
import org.gecko.sjrws.common.Headers;
import org.gecko.sjrws.common.MessageBodies;
import org.gecko.sjrws.common.MessageHeaders;
import org.gecko.sjrws.common.ResponseImpl;
import org.gecko.sjrws.common.StatusLine;
import org.gecko.sjrws.common.Types;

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
import jakarta.ws.rs.ext.ReaderInterceptor;

/** A prepared request. */
final class InvocationImpl implements Invocation {

	private static final Logger LOG = System.getLogger(InvocationImpl.class.getName());

	/** Headers which the HTTP client sets itself. */
	private static final Set<String> MANAGED = Set.of("connection", "content-length", "expect", "host", "upgrade",
			"transfer-encoding");
	/** Those of them which change the meaning of a request. The others only describe the connection. */
	private static final Set<String> MISSED = Set.of("expect", "host", "upgrade");
	/** The ones which are in the log already. */
	private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
	private static final String COOKIE = "Cookie";
	private static final String USER_AGENT = "User-Agent";
	private static final String TRANSFER_ENCODING = "Transfer-Encoding";
	/** The characters of a token in RFC 9110: methods and the names of headers consist of them. */
	private static final boolean[] TOKEN = new boolean[128];
	/**
	 * How much of the entity of an error is kept for the exception. The application did not ask for it, so a
	 * server must not be able to fill the memory with it (CWE-770).
	 */
	private static final int MAX_ERROR_ENTITY = 64 * 1024;
	/** How much is read after the value of an entity to reach its end, so that the connection can be used again. */
	private static final int MAX_REST = 8 * 1024;

	static {
		for (char c = '0'; c <= 'z'; c++) {
			TOKEN[c] = Character.isLetterOrDigit(c);
		}
		for (char c : "!#$%&'*+-.^_`|~".toCharArray()) {
			TOKEN[c] = true;
		}
	}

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
	ResponseImpl invoke(boolean endless) {
		Headers<Object> copy = new Headers<>();
		headers.forEach(copy::addAll);
		Lease lease = client.enter(config);
		try {
			return lease.call(runtime -> exchange(runtime, lease,
					new ClientRequest(client, runtime, uri, method, copy, entity, properties), endless));
		} finally {
			// a response has got a hold of its own, until it is read or closed
			lease.release();
		}
	}

	private ResponseImpl exchange(ClientRuntime runtime, Lease lease, ClientRequest request, boolean endless) {
		try {
			for (ClientRequestFilter filter : runtime.requestFilters()) {
				filter.filter(request);
				if (request.abortResponse() != null) {
					break;
				}
			}
			ResponseImpl response = request.abortResponse() == null ? send(runtime, lease, request, endless)
					: aborted(runtime, request);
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
		return response(request, null, given.getStatusInfo(), copy, new ByteArrayInputStream(content));
	}

	/**
	 * Methods and names of headers go to the connection as they are, and not every HTTP client checks
	 * them. Without this, a value from outside could add a request line or headers (CWE-113).
	 */
	private static String token(String value, String what) {
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c >= TOKEN.length || !TOKEN[c]) {
				throw new IllegalArgumentException("The " + what + " contains a character which is not allowed there, at index "
						+ i + ". The request was not sent. Only letters, digits and some signs like - are possible");
			}
		}
		if (value.isEmpty()) {
			throw new IllegalArgumentException("The " + what + " is empty. The request was not sent");
		}
		return value;
	}

	/** The name is one of {@link #MANAGED}, so the header of the application is not sent. */
	private static void ignored(String name, List<String> values, URI target) {
		if (MISSED.contains(name) && !(name.equals("host") && values.size() == 1 && values.get(0).equalsIgnoreCase(target.getRawAuthority()))
				&& REPORTED.add(name)) {
			LOG.log(Level.WARNING, "The header {0} which the application has set is not sent, the client sets it itself. {1} This "
					+ "message appears once", name, name.equals("host") ? "The host is the one of the address, so use an address "
							+ "with that name." : "It has no effect.");
		}
	}

	/** Some HTTP clients only send the lower byte of a character, which can be a line break, or replace it. */
	private static String value(String value, Connector connector) {
		for (int i = 0; i < value.length(); i++) {
			if (value.charAt(i) > 0xff || !connector.sendsInHeader(value.charAt(i))) {
				throw new IllegalArgumentException("The value of a header contains a character which cannot be sent, at index "
						+ i + ". The request was not sent. Encode the value, for example as in RFC 8187");
			}
		}
		return HeaderUtil.checked(value);
	}

	private ResponseImpl send(ClientRuntime runtime, Lease lease, ClientRequest request, boolean endless)
			throws IOException, InterruptedException {
		long start = System.nanoTime();
		String verb = token(request.getMethod(), "HTTP method");
		Body body = body(runtime, request);
		boolean success = false;
		try {
			Connector connector = client.connector();
			Headers<String> sent = new Headers<>();
			request.getStringHeaders().forEach((name, values) -> {
				token(name, "name of a header");
				if (name.equalsIgnoreCase(COOKIE)) {
					sent.putSingle(name, value(String.join("; ", values), connector));
				} else if (MANAGED.contains(name.toLowerCase(Locale.ROOT))) {
					ignored(name.toLowerCase(Locale.ROOT), values, request.getUri());
				} else {
					values.forEach(v -> sent.add(name, value(v, connector)));
				}
			});
			if (!sent.containsKey(USER_AGENT)) {
				// the default of a transport could disclose the exact versions
				sent.putSingle(USER_AGENT, "sjrws");
			}
			Connections connections = client.connections();
			TransportResponse response;
			try {
				response = connector.send(new TransportRequest(verb, request.getUri(), sent, body.content(), body.length()));
			} catch (IOException e) {
				throw new ProcessingException(Failures.describe(e, request.getUri(), connections.options(), connections.waitSetting(), client.isClosed()), e);
			}
			Headers<Object> received = headers(response.headers());
			boolean events = endless && response.status() == 200;
			InputStream content;
			if (empty(verb, response.status(), received)) {
				// nothing to read and nothing to wait for, also if the application never closes the response
				end(response.body());
				close(body.content());
				content = InputStream.nullInputStream();
			} else {
				content = content(response.body(), events ? -1 : length(received), events, asksForEvents(sent) && eventStream(received), lease,
						body.streamed() ? body.content() : null, start);
			}
			if (contradicting(received.get(HttpHeaders.CONTENT_LENGTH))) {
				close(content);
				throw new ProcessingException("The response has several Content-Length headers which differ, so its end is not "
						+ "known and it was dropped. Check the server and the proxies on the way to it");
			}
			success = true;
			return response(request, events ? null : lease, StatusLine.of(response.status()), received, content);
		} finally {
			if (!success) {
				// no transport can forget it then, and the thread which writes the entity ends
				close(body.content());
			}
		}
	}

	/**
	 * @param length bytes of the entity if the server announced them, otherwise negative
	 * @param events whether the entity is an event stream. Nobody knows when it ends, so it gets no timeout
	 *               and does not keep the extensions
	 * @param silent whether the application asked for events and gets them. Between them little or nothing comes, so the
	 *               data rate is not judged. The read timeout still ends a stream that is silent for too long
	 * @param sent   the entity of the request if another thread writes it, otherwise {@code null}
	 */
	private InputStream content(InputStream in, long length, boolean events, boolean silent, Lease lease, InputStream sent,
			long start) {
		Connections connections = client.connections();
		Duration read = events ? Duration.ZERO : connections.options().readTimeout();
		Duration total = events ? Duration.ZERO : connections.totalTimeout();
		if (events && sent == null) {
			return in;
		}
		boolean held = !events && lease.retain();
		long rate = events || silent ? 0 : connections.minDataRate();
		return new ResponseStream(in, length, connections.timeouts(), read, total, rate, start, () -> {
			close(sent);
			if (held) {
				lease.release();
			}
		});
	}

	/** The server alone must not decide that a response gets more time than others. */
	private static boolean asksForEvents(Headers<String> sent) {
		List<String> accept = sent.get(HttpHeaders.ACCEPT);
		return accept != null
				&& accept.stream().anyMatch(a -> a.toLowerCase(Locale.ROOT).contains(MediaType.SERVER_SENT_EVENTS));
	}

	/** Whether the response is announced as an event stream, also if the application reads it as a plain stream. */
	private static boolean eventStream(Headers<Object> received) {
		List<Object> types = received.get(HttpHeaders.CONTENT_TYPE);
		if (types == null || types.size() != 1) {
			return false;
		}
		String type = types.get(0).toString().trim();
		int end = type.indexOf(';');
		return MediaType.SERVER_SENT_EVENTS.equalsIgnoreCase((end < 0 ? type : type.substring(0, end)).trim());
	}

	/** Whether the headers say that there is no entity. */
	private static boolean empty(String verb, int status, Headers<Object> received) {
		if (verb.equals("HEAD") || status == 204 || status == 304) {
			return true;
		}
		List<Object> lengths = received.get(HttpHeaders.CONTENT_LENGTH);
		// with a transfer coding the length does not count, and a transport may wait for the chunks
		return lengths != null && lengths.size() == 1 && !received.containsKey(TRANSFER_ENCODING) && "0".equals(lengths.get(0).toString().trim());
	}

	/** @return the announced length of the entity, negative if there is none or it is not a single number */
	private static long length(Headers<Object> received) {
		List<Object> lengths = received.get(HttpHeaders.CONTENT_LENGTH);
		if (lengths == null || lengths.size() != 1 || received.containsKey(TRANSFER_ENCODING)) {
			return -1;
		}
		try {
			return Long.parseLong(lengths.get(0).toString().trim());
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	/**
	 * Closes the body of a response which has no entity. The transport is asked for the end before, as some
	 * drop the connection if the body is closed without it. No transport waits for the server here: the
	 * headers have said that nothing follows.
	 */
	private static void end(InputStream stream) {
		try {
			stream.read();
		} catch (IOException | RuntimeException e) {
			// then the connection is not used again
		}
		close(stream);
	}

	private static void close(InputStream stream) {
		if (stream != null) {
			try {
				stream.close();
			} catch (IOException e) {
				// nobody reads it any more
			}
		}
	}

	/** A response with two lengths is read differently by different parties (CWE-444). */
	private static boolean contradicting(List<Object> lengths) {
		if (lengths == null || lengths.size() == 1 && lengths.get(0).toString().indexOf(',') < 0) {
			return false;
		}
		Set<String> distinct = new TreeSet<>();
		for (Object length : lengths) {
			for (String part : length.toString().split(",")) {
				distinct.add(part.trim());
			}
		}
		return distinct.size() > 1;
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

	/**
	 * The size of an entity is counted as it was received. An interceptor can unpack it, and then the result has to be
	 * counted as well, or a small response fills the memory (CWE-409).
	 */
	private List<ReaderInterceptor> limited(List<ReaderInterceptor> interceptors, Class<?> type, InputStream received) {
		if (interceptors.isEmpty() || AutoCloseable.class.isAssignableFrom(type)) {
			return interceptors;
		}
		List<ReaderInterceptor> result = new ArrayList<>(interceptors);
		result.add(context -> {
			if (context.getInputStream() != received) {
				context.setInputStream(new LimitedStream(context.getInputStream(), client.connections().maxEntitySize()));
			}
			return context.proceed();
		});
		return result;
	}

	/** @param lease what the request used and the entity still holds, {@code null} if there is nothing like that */
	private ResponseImpl response(ClientRequest request, Lease lease, Response.StatusType status, Headers<Object> received,
			InputStream content) {
		return new ResponseImpl(status, received, content, (type, genericType, annotations, in) -> {
			MediaType mediaType = MessageHeaders.mediaType(received);
			ClientImpl.Task<Object, IOException> read = runtime -> {
				Object value = MessageBodies.read(runtime.providers(), limited(runtime.readerInterceptors(), type, in), type, genericType,
						annotations, mediaType == null ? MediaType.APPLICATION_OCTET_STREAM_TYPE : mediaType,
						Headers.copyOf(Headers.toStrings(received)), in, request.properties());
				if (!AutoCloseable.class.isAssignableFrom(type)) {
					// not a stream or reader, which the application reads after this
					finish(in);
				}
				return value;
			};
			if (lease != null && lease.retain()) {
				// the entity is read with the extensions of its request, they are kept until its end
				try {
					return lease.call(read);
				} finally {
					lease.release();
				}
			}
			// a buffered entity can be read much later, so extensions may have been replaced in the meantime
			return client.with(config, read);
		}, client.connections().maxEntitySize());
	}

	/**
	 * Reads up to the end of an entity whose value is complete. A parser stops after the value, for example
	 * at the last brace of a JSON document, and a connection whose response was not read to its end cannot
	 * be used again: every call would need a new one. Only a little is read, the rest of a larger entity
	 * is dropped with the connection as before.
	 */
	private static void finish(InputStream in) {
		try {
			// usually nothing is left, and that needs no buffer
			if (in.read() >= 0) {
				byte[] rest = new byte[1024];
				for (int total = 0, n = 0; n >= 0 && total < MAX_REST; total += n) {
					n = in.read(rest);
				}
			}
		} catch (IOException | RuntimeException e) {
			// the value is there, and without the end only the connection is lost
		}
	}

	/**
	 * The content is {@code null} if there is no body, the length is -1 if it is not known.
	 *
	 * @param streamed whether another thread writes the content while it is sent
	 */
	private record Body(InputStream content, long length, boolean streamed) {
	}

	private Body body(ClientRuntime runtime, ClientRequest request) throws IOException, InterruptedException {
		Object value = request.getEntity();
		if (value == null) {
			return new Body(null, 0, false);
		}
		if (!(value instanceof InputStream || value instanceof StreamingOutput || value instanceof File || value instanceof Path
				|| value instanceof Reader)) {
			EntityBuffer out = new EntityBuffer();
			write(runtime, request, out);
			return new Body(out.content(), out.size(), false);
		}
		// entities of any size: another thread writes them while they are sent. It is one of the client, as an
		// executor of the application may have no thread left, and the caller would wait for ever
		BodyPipe pipe = new BodyPipe();
		boolean success = false;
		try {
			pipe.writer(client.connections().internal().submit(() -> {
				IOException failure = null;
				try {
					ScopedValue.where(ContextLookup.CURRENT, runtime).<Void, IOException>call(() -> {
						write(runtime, request, pipe.out());
						return null;
					});
				} catch (IOException | RuntimeException | Error e) {
					// also an Error, for example a class that is missing: otherwise a part would be sent as the whole entity
					failure = e instanceof IOException io ? io : new IOException(e);
				} finally {
					pipe.finish(failure);
				}
			}));
			// the headers are complete when the first byte is written
			pipe.awaitStart();
			success = true;
			return new Body(pipe.in(), -1, true);
		} finally {
			if (!success) {
				pipe.close();
			}
		}
	}

	private void write(ClientRuntime runtime, ClientRequest request, OutputStream out) throws IOException {
		MediaType type = request.getMediaType();
		if (type == null) {
			type = MediaType.APPLICATION_OCTET_STREAM_TYPE;
			request.getHeaders().putSingle(HttpHeaders.CONTENT_TYPE, type);
		}
		request.target(out);
		try (OutputStream stream = request.getEntityStream()) {
			MessageBodies.write(runtime.providers(), runtime.writerInterceptors(), request.getEntity(), request.getEntityClass(),
					request.getEntityType(), request.getEntityAnnotations(), type, request.getHeaders(), stream,
					request.properties());
		}
	}

	@Override
	public <T> T invoke(Class<T> type) {
		return invoke(new GenericType<T>(type));
	}

	@Override
	@SuppressWarnings("unchecked")
	public <T> T invoke(GenericType<T> type) {
		ResponseImpl response = invoke(false);
		if (type.getRawType() == Response.class) {
			return (T) response;
		}
		if (response.getStatusInfo().getFamily() == Family.SUCCESSFUL) {
			return response.readEntity(type);
		}
		throw exception(buffered(client, response));
	}

	/**
	 * Reads the beginning of the entity of an error, so that the exception does not keep the connection.
	 * The read timeout is enough time for all of it, as nobody waits for this entity.
	 */
	static Response buffered(ClientImpl client, ResponseImpl response) {
		Connections connections = client.connections();
		response.bufferPrefix(Math.min(MAX_ERROR_ENTITY, connections.maxEntitySize()), connections.options().readTimeout());
		return response;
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
