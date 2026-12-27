/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.osgitech.sjrws.server;

import javax.net.ssl.SSLSession;

import org.eclipse.osgitech.sjrws.server.transport.Exchange;
import org.eclipse.osgitech.sjrws.server.transport.ServerOptions;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.cert.X509Certificate;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.eclipse.osgitech.sjrws.common.ContextLookup;
import org.eclipse.osgitech.sjrws.common.HeaderDelegates;
import org.eclipse.osgitech.sjrws.common.HeaderUtil;
import org.eclipse.osgitech.sjrws.common.Headers;
import org.eclipse.osgitech.sjrws.common.MediaTypes;
import org.eclipse.osgitech.sjrws.common.MessageHeaders;
import org.eclipse.osgitech.sjrws.common.UriUtil;
import org.eclipse.osgitech.sjrws.common.Variants;
import org.eclipse.osgitech.sjrws.spi.ContextValueProvider;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider.Injection;
import org.eclipse.osgitech.sjrws.spi.InjectionProvider.Lease;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.container.AsyncResponse;
import jakarta.ws.rs.container.CompletionCallback;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.ResponseBuilder;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.core.Variant;
import jakarta.ws.rs.sse.SseEventSink;

/** Everything which belongs to one request. */
final class ServerRequest implements ContainerRequestContext, HttpHeaders, Request, ResourceInfo, ContextLookup {

	enum Phase {
		PRE_MATCHING, MATCHING, MATCHED, RESPONSE
	}

	/** Request property with the verified certificates of the client, under the name which servlets use. */
	static final String CLIENT_CERTIFICATES = "jakarta.servlet.request.X509Certificate";

	/** More alternatives are never needed, and comparing them with the methods costs time (CWE-407). */
	static final int MAX_ACCEPT = 32;

	private record ContextValue<T>(ContextValueProvider<T> provider, T value) {
	}

	private static final Logger LOG = System.getLogger(ServerRequest.class.getName());

	final ApplicationHandler application;
	final Exchange exchange;
	final ServerOptions options;

	/** The server which received the request. */
	Router server;
	final AtomicBoolean responded = new AtomicBoolean();
	/** Registered by any thread while another one completes the request. */
	final List<CompletionCallback> completionCallbacks = new CopyOnWriteArrayList<>();
	final Map<String, Object> properties = new HashMap<>();
	Phase phase = Phase.PRE_MATCHING;
	Response abortResponse;
	ResourceMethod resourceMethod;
	Object resource;
	volatile AsyncResponseImpl asyncResponse;
	volatile EventSink eventSink;

	/** Whether an asynchronous result is not available yet. */
	volatile boolean awaiting;

	/** Whether the request has to end, because something it uses is gone. Read by an event stream which the application writes. */
	volatile boolean ended;

	/** Where the root resource comes from. */
	volatile InstanceProvider instances;

	/** Whether the exchange is complete. */
	final AtomicBoolean released = new AtomicBoolean();

	/** The method and the response, both must be complete before anything is released. */
	final AtomicInteger parts = new AtomicInteger(2);
	boolean committed;

	/** Request headers which were used to select a variant. */
	String vary;

	private final MultivaluedMap<String, String> headers;
	private final Deque<Runnable> releases = new ArrayDeque<>(2);
	private volatile boolean complete;
	private Map<Injection, Lease> leases;
	private String method;
	private UriInfoImpl uriInfo;
	private final LimitedInputStream body;
	private InputStream entity;
	private boolean entityReplaced;
	private SecurityContext securityContext;
	private FormData form;
	private Map<Class<?>, ContextValue<?>> contextValues;
	private SecurityContext currentSecurity;
	private List<String> acceptHeader;
	private List<MediaType> accepted;
	/** The value of the header from which the content type was parsed. */
	private Object contentTypeHeader;
	private MediaType contentType;

	ServerRequest(ApplicationHandler application, Exchange exchange, String path, ServerOptions options) {
		this.application = application;
		this.exchange = exchange;
		this.options = options;
		this.headers = Headers.copyOf(exchange.headers());
		this.method = exchange.method();
		this.body = new LimitedInputStream(exchange.body(), options.maxEntitySize(), declaredLength(headers));
		this.entity = body;
		this.securityContext = securityContext(exchange, properties);
		String host = headers.getFirst(HttpHeaders.HOST);
		String origin = (exchange.secure() ? "https://" : "http://") + (host == null ? exchange.localAuthority() : host);
		String relative = path.substring(application.basePath().length());
		String rawQuery = exchange.rawQuery();
		String query = rawQuery == null ? null : legal(rawQuery);
		String target = legal(path);
		try {
			URI base = application.baseUri(origin);
			// nearly every request has a target which is certainly valid, its URI is only parsed if somebody asks for it
			URI request = plain(target) && (query == null || plain(query)) ? null : URI.create(text(origin, target, query));
			this.uriInfo = new UriInfoImpl(base, request, origin, target, query, relative.isEmpty() ? "/" : relative);
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("The URI is not valid", e);
		}
	}

	static String text(String origin, String path, String query) {
		return query == null ? origin + path : origin + path + '?' + query;
	}

	/** Whether the text consists of characters which {@link URI} accepts in a path and in a query, without escapes. */
	private static boolean plain(String text) {
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c >= PLAIN.length || !PLAIN[c]) {
				return false;
			}
		}
		return true;
	}

	private static final boolean[] PLAIN = new boolean[128];
	static {
		String allowed = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~!$&'()*+,;=:@/";
		for (int i = 0; i < allowed.length(); i++) {
			PLAIN[allowed.charAt(i)] = true;
		}
	}

	/** Browsers send some characters which {@link URI} does not accept. */
	private static String legal(String text) {
		StringBuilder sb = null;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			boolean illegal = "|{}[]^`\\\"<>".indexOf(c) >= 0;
			if (illegal && sb == null) {
				sb = new StringBuilder(text.length() + 8).append(text, 0, i);
			}
			if (sb != null) {
				if (illegal) {
					sb.append('%').append(Integer.toHexString(c).toUpperCase(Locale.ROOT));
				} else {
					sb.append(c);
				}
			}
		}
		return sb == null ? text : sb.toString();
	}

	/** The user of the transport, otherwise the one of the client certificate, which is also offered as a property. */
	private static SecurityContext securityContext(Exchange exchange, Map<String, Object> properties) {
		SecurityContext given = exchange.securityContext();
		X509Certificate[] chain = exchange.clientCertificates();
		if (chain == null) {
			return given == null ? new Anonymous(exchange.secure()) : given;
		}
		properties.put(CLIENT_CERTIFICATES, chain);
		return given != null && given.getUserPrincipal() != null ? given : new Certified(chain[0].getSubjectX500Principal());
	}

	/** A client which has proven its identity with a certificate in the TLS handshake. */
	private record Certified(Principal getUserPrincipal) implements SecurityContext {

		@Override
		public boolean isUserInRole(String role) {
			return false;
		}

		@Override
		public boolean isSecure() {
			return true;
		}

		@Override
		public String getAuthenticationScheme() {
			return CLIENT_CERT_AUTH;
		}
	}

	private record Anonymous(boolean isSecure) implements SecurityContext {

		@Override
		public Principal getUserPrincipal() {
			return null;
		}

		@Override
		public boolean isUserInRole(String role) {
			return false;
		}

		@Override
		public String getAuthenticationScheme() {
			return null;
		}
	}

	/** Always shows the security context of the request, also after a filter replaced it. */
	private final class CurrentSecurity implements SecurityContext {

		@Override
		public Principal getUserPrincipal() {
			return securityContext.getUserPrincipal();
		}

		@Override
		public boolean isUserInRole(String role) {
			return securityContext.isUserInRole(role);
		}

		@Override
		public boolean isSecure() {
			return securityContext.isSecure();
		}

		@Override
		public String getAuthenticationScheme() {
			return securityContext.getAuthenticationScheme();
		}
	}

	/** The Content-Length which the server has checked, -1 if there is none. */
	private static long declaredLength(MultivaluedMap<String, String> headers) {
		String length = headers.getFirst(HttpHeaders.CONTENT_LENGTH);
		try {
			return length == null ? -1 : Long.parseLong(length);
		} catch (NumberFormatException e) {
			// a transport which is used without the checks of the router
			return -1;
		}
	}

	/** Stops reading when the entity is larger than allowed, for requests without Content-Length (CWE-770). */
	private static final class LimitedInputStream extends InputStream {

		/** A body up to this size is read into an array of its size. */
		private static final int SMALL = 64 * 1024;

		private final InputStream in;
		private long remaining;

		/** What is left of the announced length, negative if none was announced. */
		private long expected;

		/** Whether somebody has read from it, successfully or not. */
		volatile boolean used;

		/** Whether nothing is left to read. Then nobody has to skip the rest before the response. */
		volatile boolean ended;

		LimitedInputStream(InputStream in, long limit, long expected) {
			this.in = in;
			this.remaining = limit;
			this.expected = expected;
			this.ended = expected == 0;
		}

		@Override
		public int read() throws IOException {
			used = true;
			int b = in.read();
			if (b >= 0) {
				count(1);
			} else {
				ended = true;
			}
			return b;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			used = true;
			int n = in.read(buffer, offset, length);
			if (n > 0) {
				count(n);
			} else if (n < 0) {
				ended = true;
			}
			return n;
		}

		private void count(int n) {
			remaining -= n;
			if (remaining < 0) {
				throw new ClientErrorException(Status.REQUEST_ENTITY_TOO_LARGE);
			}
			if (expected > 0) {
				expected -= n;
				// the server ends the body there, so reading again only to see the end is not needed
				ended = expected <= 0;
			}
		}

		/** A small body of known length needs neither the large buffer of the default nor another read to see its end. */
		@Override
		public byte[] readAllBytes() throws IOException {
			long length = expected;
			if (length <= 0 || length > SMALL) {
				return ended ? new byte[0] : super.readAllBytes();
			}
			byte[] bytes = new byte[(int) length];
			int count = 0;
			while (count < bytes.length) {
				int n = read(bytes, count, bytes.length - count);
				if (n < 0) {
					// shorter than announced, which the server reports itself or not at all
					return Arrays.copyOf(bytes, count);
				}
				count += n;
			}
			return bytes;
		}

		@Override
		public int available() throws IOException {
			return in.available();
		}

		/**
		 * Does not close the stream of the transport. Many readers close what they have parsed, also when
		 * they fail, and the rest of the body could then not be skipped any more: the connection would
		 * end with unread bytes, which resets it before the client has the response. The transport
		 * closes its stream with the exchange.
		 */
		@Override
		public void close() {
			// see above
		}
	}

	/** Whether the application has begun to read the body of the request. It can still be doing so. */
	boolean bodyUsed() {
		return body.used;
	}

	/** Whether the body of the request was read to its end, or there is none. */
	boolean bodyEnded() {
		return body.ended;
	}

	UriInfoImpl uriInfo() {
		return uriInfo;
	}

	ResourceMethod.Chain chain() {
		return resourceMethod == null ? application.globalChain() : resourceMethod.chain;
	}

	/** Runs the action when the response is complete, at once if it already is. */
	void onRelease(Runnable action) {
		synchronized (releases) {
			if (!complete) {
				releases.push(action);
				return;
			}
		}
		action.run();
	}

	/** Services stay in use until the request is complete, each of them is kept only once. */
	@Override
	public Object value(Injection injection) {
		synchronized (releases) {
			Lease lease = leases == null ? null : leases.get(injection);
			if (lease != null) {
				return lease.value();
			}
		}
		// code of others must not run while the request is locked
		Lease acquired = injection.acquire();
		Lease kept;
		synchronized (releases) {
			kept = complete ? null : leases == null ? null : leases.get(injection);
			if (kept == null && !complete) {
				if (leases == null) {
					leases = new IdentityHashMap<>(4);
				}
				leases.put(injection, acquired);
				releases.push(acquired::release);
				return acquired.value();
			}
		}
		// another thread was faster, or the request ended meanwhile
		acquired.release();
		if (kept == null) {
			throw new IllegalStateException("The request is already complete");
		}
		return kept.value();
	}

	void release() {
		for (;;) {
			Runnable action;
			synchronized (releases) {
				action = releases.poll();
				complete = action == null;
			}
			if (action == null) {
				return;
			}
			try {
				action.run();
			} catch (RuntimeException e) {
				// the others must be released nevertheless
				LOG.log(Level.WARNING, "A component could not be released", e);
			}
		}
	}

	/** Values which stay the same and valid in every thread once the pre-matching filters are done. */
	@Override
	public Object direct(Class<?> type) {
		if (phase == Phase.PRE_MATCHING) {
			// a filter can still replace the URI
			return null;
		} else if (type == UriInfo.class) {
			return uriInfo;
		} else if (type == HttpHeaders.class || type == Request.class || type == ContainerRequestContext.class
				|| type == ResourceInfo.class) {
			return this;
		} else if (type == SecurityContext.class) {
			if (currentSecurity == null) {
				currentSecurity = new CurrentSecurity();
			}
			return currentSecurity;
		} else if (type == SSLSession.class) {
			return exchange.sslSession();
		}
		return application.lookup(type);
	}

	@Override
	public Object lookup(Class<?> type) {
		if (type == UriInfo.class) {
			return uriInfo;
		} else if (type == HttpHeaders.class || type == Request.class || type == ContainerRequestContext.class
				|| type == ResourceInfo.class) {
			return this;
		} else if (type == SecurityContext.class) {
			return securityContext;
		} else if (type == SseEventSink.class) {
			return eventSink;
		} else if (type == AsyncResponse.class) {
			return asyncResponse;
		} else if (type == SSLSession.class) {
			return exchange.sslSession();
		}
		Object value = application.lookup(type);
		if (value == null) {
			value = contextValue(type);
		}
		return value == null ? exchange.unwrap(type) : value;
	}

	private Object contextValue(Class<?> type) {
		synchronized (releases) {
			ContextValue<?> existing = contextValues == null ? null : contextValues.get(type);
			if (existing != null) {
				return existing.value();
			}
		}
		ContextValueProvider<?> provider = application.contextValueProvider(type);
		return provider == null ? null : create(type, provider);
	}

	private <T> Object create(Class<?> type, ContextValueProvider<T> provider) {
		// code of others must not run while the request is locked
		T value = provider.create(this);
		ContextValue<?> kept;
		synchronized (releases) {
			kept = complete ? null : contextValues == null ? null : contextValues.get(type);
			if (kept == null && !complete) {
				if (contextValues == null) {
					contextValues = new HashMap<>(4);
				}
				contextValues.put(type, new ContextValue<>(provider, value));
				releases.push(() -> provider.release(value, this));
				return value;
			}
		}
		// another thread was faster, or the request ended meanwhile
		provider.release(value, this);
		if (kept == null) {
			throw new IllegalStateException("The request is already complete");
		}
		return kept.value();
	}

	/** The form in the entity. The entity can still be read afterwards. */
	FormData form() {
		if (form == null) {
			MediaType type = getMediaType();
			if (type != null && MediaType.APPLICATION_FORM_URLENCODED_TYPE.isCompatible(type)) {
				try {
					byte[] content = entity.readAllBytes();
					entity = new ByteArrayInputStream(content);
					entityReplaced = true;
					form = new FormData(new String(content, StandardCharsets.UTF_8), List.of());
				} catch (IOException e) {
					throw new BadRequestException("The form cannot be read", e);
				}
			} else if (type != null && MediaType.MULTIPART_FORM_DATA_TYPE.isCompatible(type)) {
				form = new FormData(null, application.readParts(this));
			} else {
				form = FormData.EMPTY;
			}
		}
		return form;
	}

	@Override
	public Object getProperty(String name) {
		return properties.get(name);
	}

	@Override
	public Collection<String> getPropertyNames() {
		return List.copyOf(properties.keySet());
	}

	@Override
	public void setProperty(String name, Object value) {
		if (value == null) {
			properties.remove(name);
		} else {
			properties.put(name, value);
		}
	}

	@Override
	public void removeProperty(String name) {
		properties.remove(name);
	}

	@Override
	public UriInfo getUriInfo() {
		return uriInfo;
	}

	private void require(boolean allowed) {
		if (!allowed) {
			throw new IllegalStateException("This is not possible in the current phase of the request");
		}
	}

	@Override
	public void setRequestUri(URI requestUri) {
		setRequestUri(uriInfo.getBaseUri(), requestUri);
	}

	@Override
	public void setRequestUri(URI baseUri, URI requestUri) {
		require(phase == Phase.PRE_MATCHING);
		URI resolved = UriUtil.resolve(baseUri, requestUri);
		String base = baseUri.getRawPath() == null ? "/" : baseUri.getRawPath();
		String path = UriUtil.normalizePath(resolved.getRawPath() == null ? "/" : resolved.getRawPath());
		String prefix = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
		uriInfo = new UriInfoImpl(baseUri, resolved, path.startsWith(prefix + '/') ? path.substring(prefix.length()) : path);
	}

	@Override
	public Request getRequest() {
		return this;
	}

	@Override
	public String getMethod() {
		return method;
	}

	@Override
	public void setMethod(String value) {
		require(phase == Phase.PRE_MATCHING);
		method = value;
	}

	@Override
	public MultivaluedMap<String, String> getHeaders() {
		return headers;
	}

	@Override
	public MultivaluedMap<String, String> getRequestHeaders() {
		return headers;
	}

	@Override
	public List<String> getRequestHeader(String name) {
		return headers.get(name);
	}

	@Override
	public String getHeaderString(String name) {
		return MessageHeaders.string(headers, name);
	}

	/** Part of Jakarta REST 5.0, therefore without {@code @Override}. */
	public String getHeaderString(String name, String separator) {
		return MessageHeaders.string(headers, name, separator);
	}

	@Override
	public boolean containsHeaderString(String name, String separatorRegex, Predicate<String> predicate) {
		return MessageHeaders.contains(headers, name, separatorRegex, predicate);
	}

	@Override
	public boolean containsHeaderString(String name, Predicate<String> predicate) {
		return containsHeaderString(name, ",", predicate);
	}

	@Override
	public Date getDate() {
		return valid(() -> MessageHeaders.date(headers, HttpHeaders.DATE));
	}

	@Override
	public Locale getLanguage() {
		return MessageHeaders.language(headers);
	}

	@Override
	public int getLength() {
		return valid(() -> MessageHeaders.length(headers));
	}

	@Override
	public MediaType getMediaType() {
		// asked several times for a request, and parsed once for all requests with the same header
		Object value = headers.getFirst(HttpHeaders.CONTENT_TYPE);
		if (value == null) {
			return null;
		}
		if (value != contentTypeHeader) {
			try {
				contentType = application.contentType(value.toString());
			} catch (IllegalArgumentException e) {
				throw new BadRequestException("A header is not valid", e);
			}
			contentTypeHeader = value;
		}
		return contentType;
	}

	@Override
	public List<MediaType> getAcceptableMediaTypes() {
		// parsed once, unless a filter changes the header
		List<String> header = headers.get(HttpHeaders.ACCEPT);
		if (accepted == null || !Objects.equals(header, acceptHeader)) {
			String value = MessageHeaders.string(headers, HttpHeaders.ACCEPT);
			List<MediaType> parsed;
			try {
				parsed = value == null || value.isBlank() ? MediaTypes.ANY : application.accepted(value);
			} catch (IllegalArgumentException e) {
				throw new BadRequestException("A header is not valid", e);
			}
			if (parsed.size() > MAX_ACCEPT) {
				throw new BadRequestException("The Accept header has more than " + MAX_ACCEPT + " media types");
			}
			acceptHeader = header == null ? null : header.size() == 1 ? List.of(header.get(0)) : List.copyOf(header);
			accepted = parsed;
		}
		return accepted;
	}

	@Override
	public List<Locale> getAcceptableLanguages() {
		return valid(() -> MessageHeaders.acceptableLanguages(headers));
	}

	@Override
	public Map<String, Cookie> getCookies() {
		return valid(() -> MessageHeaders.cookies(headers));
	}

	private interface Parser<T> {
		T parse();
	}

	/** Headers which cannot be parsed are the fault of the client. */
	private static <T> T valid(Parser<T> parser) {
		try {
			return parser.parse();
		} catch (IllegalArgumentException e) {
			throw new BadRequestException("A header is not valid", e);
		}
	}

	@Override
	public boolean hasEntity() {
		if (!entityReplaced && headers.containsKey(HttpHeaders.CONTENT_LENGTH)) {
			return valid(() -> MessageHeaders.contentLength(headers)) > 0;
		}
		try {
			PushbackInputStream peek = entity instanceof PushbackInputStream p ? p : new PushbackInputStream(entity, 1);
			entity = peek;
			int b = peek.read();
			if (b < 0) {
				return false;
			}
			peek.unread(b);
			return true;
		} catch (IOException e) {
			throw new BadRequestException("The entity cannot be read", e);
		}
	}

	@Override
	public InputStream getEntityStream() {
		return entity;
	}

	@Override
	public void setEntityStream(InputStream input) {
		require(phase != Phase.RESPONSE);
		entity = input;
		entityReplaced = true;
	}

	@Override
	public SecurityContext getSecurityContext() {
		return securityContext;
	}

	@Override
	public void setSecurityContext(SecurityContext context) {
		require(phase != Phase.RESPONSE);
		securityContext = context;
	}

	@Override
	public void abortWith(Response response) {
		require(phase != Phase.RESPONSE);
		abortResponse = response;
	}

	@Override
	public Method getResourceMethod() {
		return resourceMethod == null ? null : resourceMethod.method();
	}

	@Override
	public Class<?> getResourceClass() {
		return resourceMethod == null ? null : resourceMethod.resourceClass();
	}

	@Override
	public Variant selectVariant(List<Variant> variants) {
		if (variants == null || variants.isEmpty()) {
			throw new IllegalArgumentException("There are no variants");
		}
		vary = Variants.vary(variants);
		return valid(() -> Variants.select(variants, headers));
	}

	private boolean safeMethod() {
		return "GET".equals(method) || "HEAD".equals(method);
	}

	@Override
	public ResponseBuilder evaluatePreconditions(EntityTag tag) {
		if (tag == null) {
			throw new IllegalArgumentException("The entity tag is null");
		}
		ResponseBuilder result = ifMatch(tag);
		return result == null ? ifNoneMatch(tag) : result;
	}

	private ResponseBuilder ifMatch(EntityTag tag) {
		String header = getHeaderString(HttpHeaders.IF_MATCH);
		if (header == null || !tag.isWeak() && matches(header, tag, false)) {
			return null;
		}
		return header.trim().equals("*") ? null : Response.status(Status.PRECONDITION_FAILED);
	}

	private ResponseBuilder ifNoneMatch(EntityTag tag) {
		String header = getHeaderString(HttpHeaders.IF_NONE_MATCH);
		if (header == null || !matches(header, tag, true)) {
			return null;
		}
		return safeMethod() ? Response.notModified(tag) : Response.status(Status.PRECONDITION_FAILED).tag(tag);
	}

	private static boolean matches(String header, EntityTag tag, boolean weak) {
		if (header.trim().equals("*")) {
			return true;
		}
		for (String element : HeaderUtil.split(header, ',')) {
			EntityTag candidate = valid(() -> (EntityTag) HeaderDelegates.find(EntityTag.class).fromString(element));
			if (candidate.getValue().equals(tag.getValue()) && (weak || !candidate.isWeak())) {
				return true;
			}
		}
		return false;
	}

	@Override
	public ResponseBuilder evaluatePreconditions(Date lastModified) {
		if (lastModified == null) {
			throw new IllegalArgumentException("The date is null");
		}
		ResponseBuilder result = ifUnmodifiedSince(lastModified);
		return result == null ? ifModifiedSince(lastModified) : result;
	}

	/** HTTP dates have a resolution of one second, and invalid ones are ignored (RFC 9110, 13.1.3). */
	private Long seconds(String header) {
		String value = headers.getFirst(header);
		try {
			return value == null ? null : HeaderDelegates.parseDate(value).getTime() / 1000;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private ResponseBuilder ifUnmodifiedSince(Date lastModified) {
		Long since = headers.containsKey(HttpHeaders.IF_MATCH) ? null : seconds(HttpHeaders.IF_UNMODIFIED_SINCE);
		return since != null && lastModified.getTime() / 1000 > since ? Response.status(Status.PRECONDITION_FAILED) : null;
	}

	private ResponseBuilder ifModifiedSince(Date lastModified) {
		Long since = headers.containsKey(HttpHeaders.IF_NONE_MATCH) || !safeMethod() ? null
				: seconds(HttpHeaders.IF_MODIFIED_SINCE);
		return since != null && lastModified.getTime() / 1000 <= since ? Response.notModified() : null;
	}

	@Override
	public ResponseBuilder evaluatePreconditions(Date lastModified, EntityTag tag) {
		if (lastModified == null || tag == null) {
			throw new IllegalArgumentException("The date or the entity tag is null");
		}
		ResponseBuilder result = evaluatePreconditions(tag);
		if (result == null) {
			result = evaluatePreconditions(lastModified);
			if (result != null) {
				result.tag(tag);
			}
		}
		return result;
	}

	@Override
	public ResponseBuilder evaluatePreconditions() {
		return headers.containsKey(HttpHeaders.IF_MATCH) ? Response.status(Status.PRECONDITION_FAILED) : null;
	}
}
