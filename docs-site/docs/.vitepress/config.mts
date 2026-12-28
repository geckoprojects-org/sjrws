import { defineConfig } from 'vitepress'

export default defineConfig({
  title: 'SJRWS',
  description: 'Small Jakarta RESTful Web Services: Client, Server und OSGi Whiteboard',
  lang: 'de-DE',
  base: '/sjrws/',
  cleanUrls: true,
  lastUpdated: true,
  themeConfig: {
    nav: [
      { text: 'Erste Schritte', link: '/start' },
      { text: 'Konfiguration', link: '/konfiguration' },
      { text: 'OSGi', link: '/osgi' },
    ],
    sidebar: [
      { text: 'Benutzen', items: [
        { text: 'Erste Schritte', link: '/start' },
        { text: 'Konfiguration', link: '/konfiguration' },
        { text: 'Betrieb', link: '/betrieb' },
        { text: 'TLS', link: '/tls' },
        { text: 'JSON', link: '/json' },
      ] },
      { text: 'OSGi', items: [
        { text: 'Whiteboard', link: '/osgi' },
        { text: 'Clients und Client-Bindung', link: '/osgi-client' },
        { text: 'Services mit @Inject', link: '/inject' },
        { text: 'Dynamik der Services', link: '/dynamik' },
        { text: 'Fehler finden', link: '/fehler' },
        { text: 'Umstieg von Jersey', link: '/umstieg' },
      ] },
      { text: 'Hintergrund', items: [
        { text: 'Architektur', link: '/architektur' },
        { text: 'Sicherheit', link: '/sicherheit' },
        { text: 'Ressourcenverbrauch', link: '/ressourcen' },
        { text: 'Eigene Transporte', link: '/transport' },
        { text: 'Kompatibilität und Tests', link: '/tests' },
      ] },
    ],
    socialLinks: [{ icon: 'github', link: 'https://github.com/geckoprojects-org/sjrws' }],
    search: { provider: 'local' },
    outline: { label: 'Auf dieser Seite' },
    docFooter: { prev: 'Zurück', next: 'Weiter' },
    lastUpdated: { text: 'Stand' },
    footer: { message: 'Eclipse Public License 2.0' },
  },
})
