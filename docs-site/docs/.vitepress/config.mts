import { defineConfig, type MarkdownRenderer } from 'vitepress'

// The pages have the same file names in both languages, so the language switch leads to the same page.
const pages = (prefix: string, t: Record<string, string>) => [
  { text: t.use, items: [
    { text: t.start, link: `${prefix}/getting-started` },
    { text: t.configuration, link: `${prefix}/configuration` },
    { text: t.operations, link: `${prefix}/operations` },
    { text: 'TLS', link: `${prefix}/tls` },
    { text: 'JSON', link: `${prefix}/json` },
  ] },
  { text: 'OSGi', items: [
    { text: 'Whiteboard', link: `${prefix}/osgi` },
    { text: t.client, link: `${prefix}/osgi-client` },
    { text: t.inject, link: `${prefix}/inject` },
    { text: t.dynamics, link: `${prefix}/dynamics` },
    { text: t.troubleshooting, link: `${prefix}/troubleshooting` },
    { text: t.migration, link: `${prefix}/migration` },
  ] },
  { text: t.background, items: [
    { text: t.architecture, link: `${prefix}/architecture` },
    { text: t.threads, link: `${prefix}/threads` },
    { text: t.comparison, link: `${prefix}/comparison` },
    { text: t.security, link: `${prefix}/security` },
    { text: t.resources, link: `${prefix}/resources` },
    { text: t.transport, link: `${prefix}/transport` },
    { text: t.tests, link: `${prefix}/tests` },
  ] },
]

const en = {
  use: 'Using it', start: 'Getting started', configuration: 'Configuration', operations: 'Operations',
  client: 'Clients and client binding', inject: 'Services with @Inject', dynamics: 'Service dynamics',
  troubleshooting: 'Troubleshooting', migration: 'Migrating from Jersey', background: 'Background',
  architecture: 'Architecture', threads: 'Threads and limits', comparison: 'Comparison with Jersey',
  security: 'Security', resources: 'Resource consumption',
  transport: 'Custom transports', tests: 'Compatibility and tests',
}

const de = {
  use: 'Benutzen', start: 'Erste Schritte', configuration: 'Konfiguration', operations: 'Betrieb',
  client: 'Clients und Client-Bindung', inject: 'Services mit @Inject', dynamics: 'Dynamik der Services',
  troubleshooting: 'Fehler finden', migration: 'Umstieg von Jersey', background: 'Hintergrund',
  architecture: 'Architektur', threads: 'Threads und Grenzen', comparison: 'Vergleich mit Jersey',
  security: 'Sicherheit', resources: 'Ressourcenverbrauch',
  transport: 'Eigene Transporte', tests: 'Kompatibilität und Tests',
}

// ```mermaid blocks become diagrams, GitHub shows them as well
const mermaid = (md: MarkdownRenderer) => {
  const fence = md.renderer.rules.fence!
  md.renderer.rules.fence = (tokens, index, ...rest) => tokens[index].info.trim() === 'mermaid'
    ? `<Mermaid code="${encodeURIComponent(tokens[index].content)}" />`
    : fence(tokens, index, ...rest)
}

export default defineConfig({
  title: 'SJRWS',
  base: '/sjrws/',
  cleanUrls: true,
  markdown: { config: mermaid },
  lastUpdated: true,
  locales: {
    root: {
      label: 'English',
      lang: 'en',
      description: 'Small Jakarta RESTful Web Services: client, server and OSGi whiteboard',
      themeConfig: {
        nav: [
          { text: en.start, link: '/getting-started' },
          { text: en.configuration, link: '/configuration' },
          { text: 'OSGi', link: '/osgi' },
        ],
        sidebar: pages('', en),
      },
    },
    de: {
      label: 'Deutsch',
      lang: 'de-DE',
      description: 'Small Jakarta RESTful Web Services: Client, Server und OSGi Whiteboard',
      themeConfig: {
        nav: [
          { text: de.start, link: '/de/getting-started' },
          { text: de.configuration, link: '/de/configuration' },
          { text: 'OSGi', link: '/de/osgi' },
        ],
        sidebar: pages('/de', de),
        outline: { label: 'Auf dieser Seite' },
        docFooter: { prev: 'Zurück', next: 'Weiter' },
        lastUpdated: { text: 'Stand' },
        langMenuLabel: 'Sprache wechseln',
        returnToTopLabel: 'Nach oben',
        sidebarMenuLabel: 'Menü',
        darkModeSwitchLabel: 'Darstellung',
      },
    },
  },
  themeConfig: {
    socialLinks: [{ icon: 'github', link: 'https://github.com/geckoprojects-org/sjrws' }],
    search: { provider: 'local' },
    footer: { message: 'Eclipse Public License 2.0' },
  },
})
