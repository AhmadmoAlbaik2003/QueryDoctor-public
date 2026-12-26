// Bundles the extension and its tests, and copies the packaged engine next to them.
import { build } from 'esbuild';
import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, globSync, mkdirSync, readFileSync, rmSync } from 'node:fs';
import * as path from 'node:path';

const jar = '../engine/target/querydoctor.jar';
if (!existsSync(jar)) {
  console.error('The engine is missing. Build it first: mvn -f engine/pom.xml package');
  process.exit(1);
}
const withRuntime = process.argv.includes('--runtime');
const jdk = process.env.TEMURIN_HOME || process.env.JAVA_HOME || '';
if (withRuntime) {
  // The package passes this Java on to others. Temurin is open source (GPL 2 with Classpath Exception), so that
  // is allowed. The license of an Oracle JDK sets more conditions.
  const release = path.join(jdk, 'release');
  if (!jdk || !existsSync(release) || !/^IMPLEMENTOR="Eclipse Adoptium"/m.test(readFileSync(release, 'utf8'))) {
    console.error(`The package needs Java from Eclipse Temurin (https://adoptium.net), not from ${jdk || 'the PATH'}. `
      + 'Set TEMURIN_HOME to the folder of a Temurin JDK 25.');
    process.exit(1);
  }
}
rmSync('dist', { recursive: true, force: true });
rmSync('out', { recursive: true, force: true });
mkdirSync('dist');
copyFileSync(jar, 'dist/querydoctor.jar');

// With --runtime: a small Java runtime for this platform in dist/runtime, which the extension
// prefers to any installed Java. The modules are those that jdeps finds in the engine, plus the
// elliptic curves for TLS.
if (withRuntime) {
  const modules = 'java.base,java.desktop,java.management,java.naming,java.security.jgss,java.sql,jdk.crypto.ec';
  execFileSync(path.join(jdk, 'bin', 'jlink'), [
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
