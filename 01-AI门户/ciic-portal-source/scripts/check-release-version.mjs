import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'

const root = resolve(import.meta.dirname, '..')
const packages = ['mateclaw-ui', 'mateclaw-webchat', 'mateclaw-desktop']
const pom = await readFile(resolve(root, 'pom.xml'), 'utf8')
const revision = pom.match(/<revision>([^<]+)<\/revision>/)?.[1]

if (!revision) throw new Error('Unable to read <revision> from pom.xml')

const mismatches = []
for (const directory of packages) {
  const pkg = JSON.parse(await readFile(resolve(root, directory, 'package.json'), 'utf8'))
  if (pkg.version !== revision) mismatches.push(`${directory}: ${pkg.version}`)
  if (String(pkg.version).includes('SNAPSHOT')) mismatches.push(`${directory}: snapshot version`)
}

const tag = process.env.GITHUB_REF_NAME || ''
if (tag.startsWith('v') && tag.slice(1) !== revision) {
  mismatches.push(`tag ${tag} does not match release version ${revision}`)
}

if (mismatches.length) {
  console.error(`Release version mismatch (expected ${revision}):`)
  mismatches.forEach(item => console.error(`  ${item}`))
  process.exitCode = 1
} else {
  console.log(`Release versions are aligned at ${revision}.`)
}
