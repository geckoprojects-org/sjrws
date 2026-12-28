/*
 * Copyright (c) 2026 Data In Motion and others.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.gecko.sjrws.tck.rest;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.gecko.sjrws.server.ApplicationHandler;
import org.gecko.sjrws.server.Router;
import org.gecko.sjrws.server.transport.ServerOptions;
import org.gecko.sjrws.server.transport.ServerTransport;
import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.arquillian.container.spi.client.container.LifecycleException;
import org.jboss.arquillian.container.spi.client.protocol.ProtocolDescription;
import org.jboss.arquillian.container.spi.client.protocol.metadata.HTTPContext;
import org.jboss.arquillian.container.spi.client.protocol.metadata.ProtocolMetaData;
import org.jboss.arquillian.container.spi.client.protocol.metadata.Servlet;
import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.ArchivePath;
import org.jboss.shrinkwrap.api.Node;
import org.jboss.shrinkwrap.descriptor.api.Descriptor;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.ext.Provider;

/**
 * Runs the web applications of the TCK. Only the servlet descriptor is evaluated, the classes are
 * already on the class path of the test.
 */
public class SjrwsContainer implements DeployableContainer<SjrwsContainerConfiguration> {

	private static final String APPLICATION = "jakarta.ws.rs.Application";

	private final Map<String, ApplicationHandler> applications = new TreeMap<>();
	private final int port = Integer.getInteger("webServerPort", 8091);
	private Router router;
	private ServerTransport.Connector connector;

	@Override
	public Class<SjrwsContainerConfiguration> getConfigurationClass() {
		return SjrwsContainerConfiguration.class;
	}

	@Override
	public void setup(SjrwsContainerConfiguration configuration) {
		// The client of the TCK leaves its connections open. With the default of 256 the server closes new
		// connections, until the idle ones have timed out, whenever the tests run faster than that.
		router = new Router(ServerOptions.of(Map.of(ServerOptions.PORT, port, ServerOptions.MAX_CONNECTIONS, 100_000)));
	}

	@Override
	public void start() throws LifecycleException {
		try {
			connector = ServiceLoader.load(ServerTransport.class).findFirst().orElseThrow().start(router, router.options());
		} catch (IOException e) {
			throw new LifecycleException("The server cannot be started", e);
		}
	}

	@Override
	public void stop() {
		connector.stop(0);
	}

	@Override
	public ProtocolDescription getDefaultProtocol() {
		return new ProtocolDescription("Servlet 5.0");
	}

	@Override
	public ProtocolMetaData deploy(Archive<?> archive) throws DeploymentException {
		String context = archive.getName().replaceFirst("\\.[a-z]+$", "");
		try {
			Application application = application(archive);
			Thread thread = Thread.currentThread();
			ClassLoader previous = thread.getContextClassLoader();
			thread.setContextClassLoader(new URLClassLoader(new URL[] { services(archive) }, previous));
			try {
				applications.put(archive.getName(), ApplicationHandler.of(application, '/' + context));
			} finally {
				thread.setContextClassLoader(previous);
			}
		} catch (ReflectiveOperationException | RuntimeException | IOException | SAXException | ParserConfigurationException e) {
			throw new DeploymentException("Cannot deploy " + archive.getName(), e);
		}
		router.setApplications(applications.values());
		HTTPContext http = new HTTPContext("localhost", port);
		http.add(new Servlet("rest", context));
		return new ProtocolMetaData().addContext(http);
	}

	/** Only the service files, the classes are already on the class path. */
	private static URL services(Archive<?> archive) throws IOException {
		var target = Paths.get("target", "services", archive.getName());
		for (Map.Entry<ArchivePath, Node> entry : archive.getContent().entrySet()) {
			String path = entry.getKey().get();
			if (path.startsWith("/WEB-INF/classes/META-INF/services/") && entry.getValue().getAsset() != null) {
				var file = target.resolve(path.substring(17));
				Files.createDirectories(file.getParent());
				try (InputStream in = entry.getValue().getAsset().openStream()) {
					Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
				}
			}
		}
		// the directory has to exist, otherwise the URL has no trailing slash
		return Files.createDirectories(target).toUri().toURL();
	}

	private static Application application(Archive<?> archive)
			throws ReflectiveOperationException, IOException, SAXException, ParserConfigurationException {
		Set<Class<?>> components = new HashSet<>();
		Class<?> applicationClass = Application.class;
		for (Map.Entry<ArchivePath, Node> entry : archive.getContent().entrySet()) {
			String path = entry.getKey().get();
			if (path.endsWith(".class") && path.startsWith("/WEB-INF/classes/")) {
				Class<?> type = Class.forName(path.substring(17, path.length() - 6).replace('/', '.'), false,
						SjrwsContainer.class.getClassLoader());
				if (type.isAnnotationPresent(Path.class) || type.isAnnotationPresent(Provider.class)) {
					components.add(type);
				}
				if (Application.class.isAssignableFrom(type) && type != Application.class && applicationClass == Application.class) {
					applicationClass = type;
				}
			}
		}
		Node descriptor = archive.get("/WEB-INF/web.xml");
		if (descriptor != null) {
			String name = applicationName(descriptor);
			if (name != null) {
				applicationClass = Class.forName(name);
			}
		}
		Application application = (Application) applicationClass.getDeclaredConstructor().newInstance();
		if (application.getClasses().isEmpty() && application.getSingletons().isEmpty()) {
			// chapter 2.3.2: without explicit classes all classes of the archive are used
			return new Application() {
				@Override
				public Set<Class<?>> getClasses() {
					return components;
				}
			};
		}
		return application;
	}

	private static String applicationName(Node descriptor) throws IOException, SAXException, ParserConfigurationException {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		Document document;
		try (InputStream in = descriptor.getAsset().openStream()) {
			document = factory.newDocumentBuilder().parse(in);
		}
		NodeList parameters = document.getElementsByTagName("init-param");
		for (int i = 0; i < parameters.getLength(); i++) {
			Element parameter = (Element) parameters.item(i);
			if (text(parameter, "param-name").equals(APPLICATION)) {
				return text(parameter, "param-value");
			}
		}
		return null;
	}

	private static String text(Element parent, String name) {
		return parent.getElementsByTagName(name).item(0).getTextContent().trim();
	}

	@Override
	public void undeploy(Archive<?> archive) {
		applications.remove(archive.getName());
		router.setApplications(applications.values());
	}

	@Override
	public void deploy(Descriptor descriptor) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void undeploy(Descriptor descriptor) {
		throw new UnsupportedOperationException();
	}
}
