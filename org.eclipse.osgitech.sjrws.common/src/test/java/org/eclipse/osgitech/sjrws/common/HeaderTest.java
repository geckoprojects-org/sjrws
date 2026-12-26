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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.Year;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Cookie;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Variant;

import org.eclipse.osgitech.sjrws.common.MessageHeaders.Weighted;

class HeaderTest {

	@Test
	void lineBreaksCannotAddHeaders() {
		for (String value : new String[] { "a\r\nX-Evil: 1", "a\nb", "a\rb", "a\0b" }) {
			assertThrows(IllegalArgumentException.class, () -> HeaderUtil.checked(value));
		}
		assertEquals("a b", HeaderUtil.checked("a b"));
	}

	@Test
	void separatorsInQuotesDoNotCount() {
		assertEquals(List.of("a=\"1,2\"", "b"), HeaderUtil.split("a=\"1,2\", b", ','));
	}

	@Test
	void acceptIsSortedByQuality() {
		assertEquals(List.of("text/html", "application/json", "*/*"), MediaTypes
				.parseAccept("*/*;q=0.1, application/json;q=0.5, text/html").stream().map(t -> t.getType() + '/' + t.getSubtype()).toList());
	}

	@Test
	void values() {
		assertEquals(MediaType.APPLICATION_JSON_TYPE, MediaType.valueOf("application/json"));
		assertTrue(EntityTag.valueOf("W/\"x\"").isWeak());
		assertEquals(60, CacheControl.valueOf("private, max-age=60").getMaxAge());
		assertEquals("v", NewCookie.valueOf("n=v; Path=/; HttpOnly").getValue());
		assertThrows(IllegalArgumentException.class, () -> MediaType.valueOf("nothing"));
	}

	@Test
	void response() {
		Response response = Response.ok("x").language(Locale.GERMAN).header("X-A", 1).build();
		assertEquals("de", response.getHeaderString("content-language"));
		assertEquals("1", response.getHeaderString("x-a"));
	}

	private static MultivaluedMap<String, Object> headers(String name, Object... values) {
		MultivaluedMap<String, Object> headers = new Headers<>();
		headers.addAll(name, values);
		return headers;
	}

	@Test
	void angleBracketsOnlyCountInLinks() {
		assertEquals(Set.of("theme", "session"), MessageHeaders.cookies(headers("Cookie", "theme=<; session=secret")).keySet());
		assertEquals(Map.of("charset", "utf-8", "a", "b<c", "d", "e"),
				MediaType.valueOf("text/plain; charset=\"utf-8\"; a=b<c; d=e").getParameters());
		assertEquals(List.of("a<b", "c", "d>e", "f"), HeaderUtil.split("a<b, c, d>e, f", ','));
		assertEquals(List.of("de", "a<b", "fr"), MessageHeaders.weighted("a<b;q=0.5, de, fr;q=0.1").stream().map(Weighted::value).toList());
		// a comma is part of a URI reference
		assertEquals(List.of("http://x/a,b", "http://x/c"),
				MessageHeaders.links(headers("Link", "<http://x/a,b>; rel=\"one\", <http://x/c>; rel=two")).stream()
						.map(l -> l.getUri().toString()).toList());
		// but only at the start of a link
		assertEquals(List.of("a=<b", "c"), HeaderUtil.splitLinks("a=<b, c"));
	}

	@Test
	void cookiesAreSeparatedBySemicolonsOnly() {
		List<Cookie> cookies = HeaderDelegates.parseCookies("a=\"x,y\"; b=2");
		assertEquals(List.of("a", "b"), cookies.stream().map(Cookie::getName).toList());
		assertEquals("x,y", cookies.get(0).getValue());
		cookies = HeaderDelegates.parseCookies("a=x,y; b=2");
		assertEquals("x,y", cookies.get(0).getValue());
		assertEquals("2", cookies.get(1).getValue());
		// a quote which is not closed does not hide the next cookie
		assertEquals(List.of("a", "session"), HeaderDelegates.parseCookies("a=\"x; session=s").stream().map(Cookie::getName).toList());
		Cookie cookie = Cookie.valueOf("$Version=\"1\"; Customer=\"WILE_E_COYOTE\"; $Path=\"/acme\"");
		assertEquals("WILE_E_COYOTE", cookie.getValue());
		assertEquals("/acme", cookie.getPath());
		assertEquals(1, cookie.getVersion());
	}

	@Test
	void cookiesCannotAddAttributes() {
		assertEquals("pref=x;Version=1;Comment=a comment;Path=/a b",
				new NewCookie.Builder("pref").value("x").comment("a comment").path("/a b").build().toString());
		assertEquals("a=\"b\";Version=1", new NewCookie.Builder("a").value("\"b\"").build().toString());
		assertEquals("a=;Version=1", new NewCookie.Builder("a").build().toString());
		for (String value : new String[] { "x; Domain=evil.example", "x,y", "x y", "a\"b", "a\\b", "a\tb", "\u00e4", "a\u007fb" }) {
			assertThrows(IllegalArgumentException.class, () -> new NewCookie.Builder("pref").value(value).build().toString(), value);
			assertThrows(IllegalArgumentException.class, () -> new Cookie.Builder("pref").value(value).build().toString(), value);
		}
		for (String name : new String[] { "a=b; Domain=evil.example; x", "a b", "a;b", "" }) {
			assertThrows(IllegalArgumentException.class, () -> new NewCookie.Builder(name).value("v").build().toString(), name);
			assertThrows(IllegalArgumentException.class, () -> new Cookie.Builder(name).value("v").build().toString(), name);
		}
		assertThrows(IllegalArgumentException.class,
				() -> new NewCookie.Builder("a").value("v").path("/x; Domain=evil.example").build().toString());
		assertThrows(IllegalArgumentException.class, () -> new NewCookie.Builder("a").value("v").domain("x;y").build().toString());
		assertThrows(IllegalArgumentException.class, () -> new NewCookie.Builder("a").value("v").comment("x\ny").build().toString());
		assertThrows(IllegalArgumentException.class, () -> new Cookie.Builder("a").value("v").path("/;x").build().toString());
		// the message must not repeat the value, it comes from outside
		String message = assertThrows(IllegalArgumentException.class,
				() -> new NewCookie.Builder("a").value("se;cret").build().toString()).getMessage();
		assertFalse(message.contains("cret"), message);
	}

	@Test
	void unusualSetCookieHeadersAreRead() {
		Date first = new Date(1000);
		assertEquals(first, NewCookie.valueOf("sid=deleted; expires=Thu, 01-Jan-70 00:00:01 GMT; path=/").getExpiry());
		assertEquals(first, NewCookie.valueOf("sid=deleted; expires=Thu, 01-Jan-1970 00:00:01 GMT; path=/").getExpiry());
		assertEquals(first, NewCookie.valueOf("sid=deleted; expires=Thu Jan  1 00:00:01 1970").getExpiry());
		assertEquals(first, NewCookie.valueOf("sid=deleted; expires=Thu, 01 Jan 1970 00:00:01 GMT").getExpiry());
		assertEquals(Date.from(Instant.parse("2021-06-09T10:18:14Z")),
				NewCookie.valueOf("sid=1; expires=Wed, 09 Jun 2021 10:18:14 -0500").getExpiry());
		assertEquals(Date.from(Instant.parse("2069-06-09T01:02:03Z")), NewCookie.valueOf("sid=1; expires=9 jun 69 1:2:3").getExpiry());
		// what is no date or no number is ignored
		NewCookie cookie = NewCookie.valueOf("sid=1; Max-Age=abc; Version=x; expires=tomorrow; Path=/p; Secure");
		assertEquals(NewCookie.DEFAULT_MAX_AGE, cookie.getMaxAge());
		assertNull(cookie.getExpiry());
		assertEquals("/p", cookie.getPath());
		assertTrue(cookie.isSecure());
		for (String date : new String[] { "31 Feb 2021 10:00:00", "1 Jan 1600 10:00:00", "1 Jan 2021 24:00:00", "1 Jan 2021 10:60:00",
				"1 Jan 2021 10:00:60", "0 Jan 2021 10:00:00", "1 Jan 2021", "1 Jan 2021 100:00:00", "" }) {
			assertNull(NewCookie.valueOf("sid=1; expires=" + date).getExpiry(), date);
		}
		// one header which is no cookie does not hide the others
		Map<String, NewCookie> cookies = MessageHeaders
				.newCookies(headers("Set-Cookie", "a=1; Max-Age=abc", "=broken", "no cookie", "b=2; expires=never"));
		assertEquals(Set.of("a", "b"), cookies.keySet());
		assertThrows(IllegalArgumentException.class, () -> NewCookie.valueOf("no cookie"));
	}

	@Test
	void dates() {
		Date date = Date.from(Instant.parse("1994-11-06T08:49:37Z"));
		assertEquals(date, HeaderDelegates.parseDate("Sun, 06 Nov 1994 08:49:37 GMT"));
		assertEquals(date, HeaderDelegates.parseDate("Sunday, 06-Nov-94 08:49:37 GMT"));
		assertEquals(date, HeaderDelegates.parseDate("Sun Nov  6 08:49:37 1994"));
		assertEquals(Date.from(Instant.parse("1994-11-16T08:49:37Z")), HeaderDelegates.parseDate("Wed Nov 16 08:49:37 1994"));
		// two digits are a year of this century as long as it is not more than 50 years ahead
		int year = Year.now(ZoneOffset.UTC).getValue() + 1;
		assertEquals(Date.from(Instant.parse(year + "-11-06T08:49:37Z")),
				HeaderDelegates.parseDate("Friday, 06-Nov-" + String.format("%02d", year % 100) + " 08:49:37 GMT"));
		for (String invalid : new String[] { "Mon, 06 Nov 1994 08:49:37 GMT", "yesterday", "", "06 Nov", "Sunday, 06-Nov-94" }) {
			assertThrows(IllegalArgumentException.class, () -> HeaderDelegates.parseDate(invalid), invalid);
		}
		assertEquals("Sun, 06 Nov 1994 08:49:37 GMT", HeaderDelegates.formatDate(date));
		// what the format cannot express is written as the nearest date
		assertEquals("Fri, 31 Dec 9999 23:59:59 GMT", HeaderDelegates.formatDate(new Date(Long.MAX_VALUE)));
		assertEquals("Mon, 01 Jan 0001 00:00:00 GMT", HeaderDelegates.formatDate(new Date(Long.MIN_VALUE)));
	}

	@Test
	void entityTags() {
		assertEquals("a b", EntityTag.valueOf("\"a b\"").getValue());
		assertEquals("", EntityTag.valueOf("\"\"").getValue());
		assertEquals("W/\"x\"", new EntityTag("x", true).toString());
		assertEquals("\"a\\b\"", new EntityTag("a\\b").toString());
		assertEquals("a\\b", EntityTag.valueOf("\"a\\b\"").getValue());
		for (String invalid : new String[] { "abc", "w/\"abc\"", "*", "\"a\"b\"", "\"", "W/", "\"a\" x" }) {
			assertThrows(IllegalArgumentException.class, () -> EntityTag.valueOf(invalid), invalid);
		}
		assertThrows(IllegalArgumentException.class, () -> new EntityTag("a\"b").toString());
		assertThrows(IllegalArgumentException.class, () -> new EntityTag("a\nb").toString());
	}

	@Test
	void weights() {
		assertEquals(List.of(new Weighted("de", 0.9), new Weighted("en", 0.8), new Weighted("it", 0.2), new Weighted("fr", 0.1),
				new Weighted("en-gb", 0)), MessageHeaders.weighted("en-gb;q=0, en;q=0.8, de; q=0.9, fr;Q=0.1, it;level=1;q=0.2"));
		assertEquals(1.0, MediaTypes.quality("1.000"));
		assertEquals(0.0, MediaTypes.quality("0"));
		assertEquals(0.333, MediaTypes.quality("0.333"));
		for (String invalid : new String[] { "NaN", "1e-400", "0x1p-1", "5", "1.1", "-0", "+1", ".5", "", " 1", "0,5", "Infinity" }) {
			assertThrows(IllegalArgumentException.class, () -> MediaTypes.quality(invalid), invalid);
		}
		assertThrows(IllegalArgumentException.class, () -> MediaTypes.parseAccept("text/html;q=0.5, application/json;q=NaN"));
	}

	@Test
	void longestLanguageRangeDecides() {
		MultivaluedMap<String, String> request = new Headers<>();
		request.add("Accept-Language", "en-gb;q=0, en;q=0.8");
		assertNull(Variants.select(Variant.languages(Locale.UK).add().build(), request));
		assertEquals(Locale.US, Variants.select(Variant.languages(Locale.UK, Locale.US).add().build(), request).getLanguage());
		request.putSingle("Accept-Language", "en;q=0.1, en-gb;q=0.9, *;q=0.5");
		assertEquals(Locale.UK, Variants.select(Variant.languages(Locale.US, Locale.GERMAN, Locale.UK).add().build(), request).getLanguage());
		assertEquals(Locale.GERMAN, Variants.select(Variant.languages(Locale.US, Locale.GERMAN).add().build(), request).getLanguage());
		// a variant in English does not satisfy who asks for American English only
		request.putSingle("Accept-Language", "en-US");
		assertNull(Variants.select(Variant.languages(Locale.ENGLISH).add().build(), request));
	}

	@Test
	void links() {
		Link link = Link.valueOf("<http://x/y>; rel=\"next\"; crossorigin; title=\"a>b;c\"");
		assertEquals("next", link.getRel());
		assertEquals("", link.getParams().get("crossorigin"));
		assertEquals("a>b;c", link.getTitle());
		assertThrows(IllegalArgumentException.class, () -> Link.valueOf("</>>"));
		assertThrows(IllegalArgumentException.class, () -> Link.valueOf("<http://x/y>; a b=c"));
		assertThrows(IllegalArgumentException.class, () -> Link.fromUri("http://x/y").param("ti tle", "x"));
		assertThrows(IllegalArgumentException.class, () -> Link.fromUri("http://x/y").param("a;b", "x"));
		// one element which is no link does not hide the others
		assertEquals(1, MessageHeaders.links(headers("Link", "nothing, <http://x/c>; rel=two")).size());
	}
}
