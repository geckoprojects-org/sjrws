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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;

import org.eclipse.osgitech.sjrws.common.MediaTypes;

import jakarta.ws.rs.NotAcceptableException;
import jakarta.ws.rs.NotAllowedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.NotSupportedException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** Finds the resource method for a request, see chapter 3.7.2 of the specification. */
final class RequestMatcher {

	/** A class whose path matches, with the instance if a locator returned one. */
	private record ClassMatch(ResourceClass type, Matcher matcher, Object instance) {
	}

	private record MethodMatch(ClassMatch owner, ResourceMethod method, Matcher matcher) {
	}

	/** A possible response type, see step 6 of chapter 3.8. */
	private record Combination(MediaType type, int specificity, double q, double qs, int distance) {

		private static final Comparator<Combination> BEST_FIRST = Comparator.comparingInt(Combination::specificity)
				.thenComparingDouble(Combination::q).thenComparingDouble(Combination::qs).reversed()
				.thenComparingInt(Combination::distance);
	}

	/** The most specific path first, and with the same path the methods before the locator. */
	private static final Comparator<MethodMatch> BEST_FIRST = Comparator.comparing((MethodMatch m) -> m.method().pattern())
			.thenComparing(m -> m.method().httpMethod() == null);

	private final ApplicationHandler application;
	private final List<ResourceClass> roots;

	RequestMatcher(ApplicationHandler application, List<ResourceClass> roots) {
		this.application = application;
		this.roots = roots.stream().sorted(Comparator.comparing(ResourceClass::pattern)).toList();
	}

	/** Sets the resource method and its instance, or returns the response for an OPTIONS request. */
	Response match(ServerRequest request) {
		UriInfoImpl uriInfo = request.uriInfo();
		String path = uriInfo.matchingPath();
		List<ClassMatch> classes = new ArrayList<>(2);
		PathPattern best = null;
		for (ResourceClass root : roots) {
			if (best != null && !root.pattern().sameAs(best) || !root.pattern().canMatch(path)) {
				continue;
			}
			Matcher matcher = root.pattern().matcher(path);
			if (matcher.matches()) {
				String tail = root.pattern().tail(matcher);
				if (tail.length() > 1 && root.subResourceMethods().isEmpty()) {
					continue;
				}
				best = root.pattern();
				classes.add(new ClassMatch(root, matcher, null));
			}
		}
		if (classes.isEmpty()) {
			throw new NotFoundException();
		}
		int offset = 0;
		while (true) {
			ClassMatch first = classes.get(0);
			int tailStart = first.matcher() == null ? offset : offset + first.type().pattern().tailStart(first.matcher());
			String tail = path.substring(tailStart);
			List<MethodMatch> methods = methods(classes, tail, request.getMethod());
			if (methods.get(0).method().httpMethod() != null) {
				MethodMatch selected = select(request, methods);
				if (selected == null) {
					return Response.ok().allow(allowed(methods)).build();
				}
				enter(request, selected, path, offset, tailStart);
				request.resourceMethod = selected.method();
				return null;
			}
			MethodMatch locator = methods.get(0);
			Object instance = enter(request, locator, path, offset, tailStart);
			Object next = application.locate(request, locator.method(), instance);
			if (next == null) {
				throw new NotFoundException();
			}
			classes = List.of(new ClassMatch(application.subResource(next.getClass()), null, next));
			offset = tailStart + locator.method().pattern().tailStart(locator.matcher());
		}
	}

	/** Records the match and returns the instance on which the method is called. */
	private Object enter(ServerRequest request, MethodMatch match, String path, int offset, int tailStart) {
		UriInfoImpl uriInfo = request.uriInfo();
		ClassMatch owner = match.owner();
		if (owner.matcher() != null) {
			uriInfo.matched(owner.type().pattern(), owner.matcher(), path, offset);
		}
		if (!match.method().pattern().template().isEmpty()) {
			uriInfo.matched(match.method().pattern(), match.matcher(), path, tailStart);
		}
		Object instance = owner.instance() == null ? application.instance(request, owner.type()) : owner.instance();
		uriInfo.matchedResource(instance);
		request.resource = instance;
		return instance;
	}

	/** The candidate methods, which all have the same path, or a single locator. */
	private static List<MethodMatch> methods(List<ClassMatch> classes, String tail, String httpMethod) {
		List<MethodMatch> result = new ArrayList<>(4);
		if (tail.length() <= 1) {
			for (ClassMatch owner : classes) {
				for (ResourceMethod method : owner.type().resourceMethods()) {
					result.add(new MethodMatch(owner, method, null));
				}
			}
			if (!result.isEmpty()) {
				return result;
			}
		}
		for (ClassMatch owner : classes) {
			for (ResourceMethod method : owner.type().subResourceMethods()) {
				if (!method.pattern().canMatch(tail)) {
					continue;
				}
				Matcher matcher = method.pattern().matcher(tail);
				if (matcher.matches()) {
					result.add(new MethodMatch(owner, method, matcher));
				}
			}
		}
		if (result.isEmpty()) {
			throw new NotFoundException();
		}
		if (result.size() > 1) {
			result.sort(BEST_FIRST);
		}
		List<MethodMatch> best = null;
		for (int i = 0; i < result.size();) {
			MethodMatch first = result.get(i);
			if (first.method().httpMethod() == null) {
				return best == null ? List.of(first) : best;
			}
			List<MethodMatch> same = new ArrayList<>(4);
			for (; i < result.size() && result.get(i).method().pattern().sameAs(first.method().pattern())
					&& result.get(i).method().httpMethod() != null; i++) {
				same.add(result.get(i));
			}
			// a less specific path is used if it is the only one which supports the HTTP method
			for (MethodMatch match : same) {
				if (supports(match, httpMethod)) {
					return same;
				}
			}
			best = best == null ? same : best;
		}
		return best;
	}

	private static boolean supports(MethodMatch match, String httpMethod) {
		String own = match.method().httpMethod();
		return own.equals(httpMethod) || own.equals("GET") && httpMethod.equals("HEAD");
	}

	private static Set<String> allowed(List<MethodMatch> methods) {
		Set<String> result = new LinkedHashSet<>();
		for (MethodMatch match : methods) {
			result.add(match.method().httpMethod());
			if ("GET".equals(match.method().httpMethod())) {
				result.add("HEAD");
			}
		}
		result.add("OPTIONS");
		return result;
	}

	/** Step 3. Returns {@code null} for an OPTIONS request without a method for it. */
	private MethodMatch select(ServerRequest request, List<MethodMatch> methods) {
		String httpMethod = request.getMethod();
		List<MethodMatch> candidates = filter(methods, m -> m.method().httpMethod().equals(httpMethod));
		if (candidates.isEmpty() && "HEAD".equals(httpMethod)) {
			candidates = filter(methods, m -> "GET".equals(m.method().httpMethod()));
		}
		if (candidates.isEmpty()) {
			if ("OPTIONS".equals(httpMethod)) {
				return null;
			}
			Set<String> allowed = allowed(methods);
			throw new NotAllowedException(Response.status(Response.Status.METHOD_NOT_ALLOWED).allow(allowed).build());
		}
		MediaType contentType = request.getMediaType();
		if (contentType != null) {
			MediaType type = contentType;
			candidates = filter(candidates, m -> consumes(m.method(), type) >= 0);
			if (candidates.isEmpty()) {
				throw new NotSupportedException();
			}
		}
		List<MediaType> accepted = request.getAcceptableMediaTypes();
		if (candidates.size() == 1 && accepted == MediaTypes.ANY) {
			return candidates.get(0);
		}
		MediaType type = contentType;
		MethodMatch best = null;
		Combination bestCombination = null;
		int bestConsumes = -1;
		for (MethodMatch candidate : candidates) {
			List<MediaType> produces = candidate.method().produces().isEmpty() ? MediaTypes.ANY : candidate.method().produces();
			Combination combination = combine(accepted, produces);
			if (combination == null) {
				continue;
			}
			int consumes = consumes(candidate.method(), type == null ? MediaType.WILDCARD_TYPE : type);
			int order = best == null ? -1 : Integer.compare(bestConsumes, consumes);
			if (order < 0 || order == 0 && Combination.BEST_FIRST.compare(combination, bestCombination) < 0) {
				best = candidate;
				bestCombination = combination;
				bestConsumes = consumes;
			}
		}
		if (best == null) {
			throw new NotAcceptableException();
		}
		return best;
	}

	private static List<MethodMatch> filter(List<MethodMatch> methods, Function<MethodMatch, Boolean> condition) {
		List<MethodMatch> result = new ArrayList<>(methods.size());
		for (MethodMatch method : methods) {
			if (condition.apply(method)) {
				result.add(method);
			}
		}
		return result;
	}

	private static int consumes(ResourceMethod method, MediaType type) {
		return MediaTypes.bestMatch(method.consumes().isEmpty() ? MediaTypes.ANY : method.consumes(), type);
	}

	private static Combination combine(List<MediaType> accepted, List<MediaType> produced) {
		Combination best = null;
		// once for each produced type and not for each pair, the client decides how long its list is
		boolean[] excluded = new boolean[produced.size()];
		for (int i = 0; i < excluded.length; i++) {
			excluded[i] = excluded(accepted, produced.get(i));
		}
		for (MediaType a : accepted) {
			double q = MediaTypes.quality(a, "q");
			if (q == 0) {
				continue;
			}
			for (int i = 0; i < excluded.length; i++) {
				MediaType p = produced.get(i);
				if (excluded[i] || !MediaTypes.compatible(a, p)) {
					continue;
				}
				MediaType specific = MediaTypes.specificity(p) >= MediaTypes.specificity(a) ? p : a;
				Combination combination = new Combination(MediaTypes.stripQuality(specific), MediaTypes.specificity(specific), q,
						MediaTypes.quality(p, "qs"), Math.abs(MediaTypes.specificity(p) - MediaTypes.specificity(a)));
				if (best == null || Combination.BEST_FIRST.compare(combination, best) < 0) {
					best = combination;
				}
			}
		}
		return best;
	}

	/** Tells whether the client rejects exactly this type with q=0. */
	private static boolean excluded(List<MediaType> accepted, MediaType type) {
		for (MediaType a : accepted) {
			if (MediaTypes.specificity(a) == 2 && a.isCompatible(type) && MediaTypes.quality(a, "q") == 0) {
				return MediaTypes.specificity(type) == 2;
			}
		}
		return false;
	}

	/**
	 * The media type of the response, see chapter 3.8.
	 *
	 * @param writable the types of the writers for the entity. They are asked if only a wildcard is left, for
	 *                 which the specification names {@code application/octet-stream}: if exactly one concrete type
	 *                 among them fits, the entity is sent as that, a text as {@code text/plain} for example.
	 */
	static MediaType responseType(List<MediaType> accepted, List<MediaType> produced, Supplier<List<MediaType>> writable) {
		Combination best = combine(accepted, produced);
		if (best == null) {
			throw new NotAcceptableException();
		}
		if (best.specificity() == 2) {
			return best.type();
		}
		if (best.type().isWildcardType() || "application".equals(best.type().getType())) {
			MediaType only = null;
			for (MediaType type : writable.get()) {
				if (MediaTypes.specificity(type) != 2 || !type.isCompatible(best.type()) || combine(accepted, List.of(type)) == null) {
					continue;
				}
				MediaType plain = MediaTypes.stripQuality(type);
				if (only != null && !only.equals(plain)) {
					return MediaType.APPLICATION_OCTET_STREAM_TYPE;
				}
				only = plain;
			}
			return only == null ? MediaType.APPLICATION_OCTET_STREAM_TYPE : only;
		}
		throw new NotAcceptableException();
	}
}
