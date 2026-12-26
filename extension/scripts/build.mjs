// Bundles the extension and its tests, and copies the packaged engine next to them.
import { build } from 'esbuild';
import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, globSync, mkdirSync, rmSync } from 'node:fs';
import * as path from 'node:path';

const jar = '../engine/target/querydoctor.jar';
if (!existsSync(jar)) {
  console.error('The engine is missing. Build it first: mvn -f engine/pom.xml package');
  process.exit(1);
}
rmSync('dist', { recursive: true, force: true });
rmSync('out', { recursive: true, force: true });
mkdirSync('dist');
copyFileSync(jar, 'dist/querydoctor.jar');

// With --runtime: a small Java runtime for this platform in dist/runtime, which the extension
// prefers to any installed Java. The modules are those that jdeps finds in the engine, plus the
// elliptic curves for TLS.
if (process.argv.includes('--runtime')) {
  const home = process.env.JAVA_HOME;
  const jlink = home ? path.join(home, 'bin', 'jlink') : 'jlink';
  const modules = 'java.base,java.desktop,java.management,java.naming,java.security.jgss,java.sql,jdk.crypto.ec';
  execFileSync(jlink, [
    '--add-modules', modules, '--output', 'dist/runtime',
    '--strip-debug', '--no-header-files', '--no-man-pages', '--compress=zip-6',
  ], { stdio: 'inherit' });
}

const common = { bundle: true, platform: 'node', format: 'cjs', target: 'node22', logLevel: 'warning' };
await build({ ...common, entryPoints: ['src/extension.ts'], outfile: 'dist/extension.js', external: ['vscode'] });
await build({
  ...common,
  entryPoints: ['test/runVsCode.ts', ...globSync('test/vscode/*.ts')],
  outbase: 'test',
  outdir: 'out',
  external: ['vscode', 'mocha', '@vscode/test-electron'],
  sourcemap: 'inline',
});
// The unit tests and the sources stay separate files. In a bundle, the coverage of a source file is lost.
await build({
  ...common,
  bundle: false,
  entryPoints: [...globSync('src/**/*.ts'), ...globSync('test/{unit,support}/*.ts')],
  outbase: '.',
  outdir: 'out',
  sourcemap: 'inline',
});
