<script setup>
// Draws the ```mermaid blocks of the pages. The library is only loaded by pages which have one.
import { onMounted, ref, useId, watch } from 'vue'
import { useData } from 'vitepress'

const props = defineProps({ code: { type: String, required: true } })
const { isDark } = useData()
const id = 'mermaid-' + useId()
const source = decodeURIComponent(props.code)
const svg = ref('')

async function draw() {
  const { default: mermaid } = await import('mermaid')
  mermaid.initialize({
    startOnLoad: false,
    securityLevel: 'strict',
    theme: isDark.value ? 'dark' : 'neutral',
    // the texts have their own line breaks
    flowchart: { wrappingWidth: 400 },
  })
  svg.value = (await mermaid.render(id, source)).svg
}

onMounted(draw)
watch(isDark, draw)
</script>

<template>
  <div v-if="svg" class="mermaid-diagram" v-html="svg" />
  <pre v-else><code>{{ source }}</code></pre>
</template>

<style scoped>
.mermaid-diagram { margin: 16px 0; overflow-x: auto; }
.mermaid-diagram :deep(svg) { margin: 0 auto; }
</style>
