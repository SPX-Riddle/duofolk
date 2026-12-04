import { mkdir, readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const coordinates = (node) => {
  for (const key of ['groupId', 'artifactId', 'version', 'type']) {
    if (typeof node?.[key] !== 'string' || !node[key].trim() || node[key].includes('${')) {
      throw new Error(`Missing or unresolved Maven ${key}`);
    }
  }
  if (/[\s\[\](),]/.test(node.version)) throw new Error('Maven version was not resolved');
  const qualifiers = new URLSearchParams();
  if (node.classifier) qualifiers.set('classifier', node.classifier);
  if (node.type !== 'jar') qualifiers.set('type', node.type);
  const suffix = qualifiers.size ? `?${qualifiers}` : '';
  return `pkg:maven/${encodeURIComponent(node.groupId)}/${encodeURIComponent(node.artifactId)}@${encodeURIComponent(node.version)}${suffix}`;
};

/** Use Maven's resolved trees, including every scope, rather than resolving POMs through a public registry. */
export function aggregateSbom(trees) {
  if (!Array.isArray(trees) || trees.length < 2) throw new Error('Missing reactor dependency trees');
  const components = new Map();
  const dependencies = new Map();
  function visit(node) {
    const ref = coordinates(node);
    const children = node.children ?? [];
    if (!Array.isArray(children)) throw new Error('Invalid Maven dependency children');
    components.set(ref, {
      type: 'library',
      'bom-ref': ref,
      group: node.groupId,
      name: node.artifactId,
      version: node.version,
      purl: ref,
    });
    if (!dependencies.has(ref)) dependencies.set(ref, new Set());
    for (const child of children) dependencies.get(ref).add(visit(child));
    return ref;
  }
  const roots = trees.map(visit);
  const rootRef = roots[0];
  const root = { ...components.get(rootRef), type: 'application' };
  components.delete(rootRef);
  for (const ref of roots.slice(1)) dependencies.get(rootRef).add(ref);
  if (![...components.values()].some(component => component.group !== root.group)) {
    throw new Error('No third-party dependencies were resolved');
  }
  return {
    bomFormat: 'CycloneDX',
    specVersion: '1.6',
    version: 1,
    metadata: { component: root },
    components: [...components.values()].sort((a, b) => a.purl.localeCompare(b.purl)),
    dependencies: [...dependencies].sort(([a], [b]) => a.localeCompare(b)).map(([ref, children]) => ({
      ref, dependsOn: [...children].sort(),
    })),
  };
}

export async function generateSbom(serverRoot) {
  const pom = await readFile(path.join(serverRoot, 'pom.xml'), 'utf8');
  const block = pom.match(/<modules>([\s\S]*?)<\/modules>/)?.[1];
  const modules = [...(block ?? '').matchAll(/<module>\s*([^<]+?)\s*<\/module>/g)].map(match => match[1]);
  if (!modules.length || new Set(modules).size !== modules.length) {
    throw new Error('Missing or duplicate reactor modules');
  }
  for (const module of modules) {
    if (!/^[a-zA-Z0-9_-]+(?:\/[a-zA-Z0-9_-]+)*$/.test(module)) throw new Error('Invalid reactor module path');
  }
  const trees = await Promise.all(['.', ...modules].map(async module => JSON.parse(
    await readFile(path.join(serverRoot, module, 'target/security-dependencies.json'), 'utf8'),
  )));
  const sbom = aggregateSbom(trees);
  await mkdir(path.join(serverRoot, 'target'), { recursive: true });
  const output = path.join(serverRoot, 'target/security.bom.cdx.json');
  await writeFile(output, JSON.stringify(sbom, null, 2) + '\n');
  console.log(`SBOM: ${modules.length} modules, ${sbom.components.length} resolved components; compile/runtime/provided/system/test scopes retained`);
  return output;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === path.resolve(process.argv[1])) {
  await generateSbom(path.resolve(process.argv[2] ?? path.join(import.meta.dirname, '..')));
}
