import { createRequire } from 'node:module'
import { readdir, readFile } from 'node:fs/promises'
import { extname, join, relative, resolve } from 'node:path'

const repoRoot = resolve(import.meta.dirname, '..')
const uiRoot = process.env.MATECLAW_UI_ROOT
  ? resolve(process.env.MATECLAW_UI_ROOT)
  : join(repoRoot, 'mateclaw-ui')
const requireFromUi = createRequire(join(uiRoot, 'package.json'))
const ts = requireFromUi('typescript')
const sourceRoot = join(uiRoot, 'src')
const findings = []

async function walk(directory) {
  const entries = await readdir(directory, { withFileTypes: true })
  for (const entry of entries) {
    const path = join(directory, entry.name)
    if (entry.isDirectory()) await walk(path)
    else if (entry.isFile() && ['.ts', '.vue'].includes(extname(entry.name))) await inspect(path)
  }
}

function inspectSource(file, source) {
  const sourceFile = ts.createSourceFile(file, source, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS)
  function visit(node) {
    if (ts.isNumericLiteral(node) || node.kind === ts.SyntaxKind.BigIntLiteral) {
      const raw = node.getText(sourceFile).replaceAll('_', '').replace(/n$/, '')
      if (/^\d{16,}$/.test(raw)) {
        const line = sourceFile.getLineAndCharacterOfPosition(node.getStart(sourceFile)).line + 1
        findings.push(`${relative(uiRoot, file)}:${line}: ${node.getText(sourceFile)}`)
      }
    }
    ts.forEachChild(node, visit)
  }
  visit(sourceFile)
}

async function inspect(file) {
  const content = await readFile(file, 'utf8')
  if (extname(file) === '.ts') {
    inspectSource(file, content)
    return
  }
  const scriptBlock = /<script\b[^>]*>([\s\S]*?)<\/script>/gi
  for (const match of content.matchAll(scriptBlock)) inspectSource(file, match[1])
}

await walk(sourceRoot)
if (findings.length) {
  console.error('Unsafe 16+ digit numeric literals found. Keep Snowflake IDs as strings:')
  for (const finding of findings) console.error(`  ${finding}`)
  process.exitCode = 1
} else {
  console.log('Snowflake precision check passed.')
}
