import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';

const source = new URL('../rocketmq/', import.meta.url);
const secret = 'a'.repeat(64);

async function fixture(t) {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'duofolk-mq-init-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  await cp(source, path.join(directory, 'rocketmq'), { recursive: true });
  const javaHome = path.join(directory, 'jdk');
  await mkdir(path.join(javaHome, 'bin'), { recursive: true });
  await writeFile(path.join(javaHome, 'bin/java'), `#!${process.execPath}
const fs = require('node:fs');
const args = process.argv.slice(2);
fs.appendFileSync(process.env.TRACE, JSON.stringify(args) + '\\n');
if (process.env.FAIL === '1') {
  console.error('diagnostic-exception credential=${secret}');
  process.exit(7);
}
const topic = args[args.indexOf('-t') + 1];
console.log('create topic ' + topic + ' success');
if (process.env.SPURIOUS === '1') process.exit(1);
`, { mode: 0o755 });
  const tools = path.join(directory, 'tools');
  await mkdir(tools);
  await writeFile(path.join(tools, 'sleep'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
  const trace = path.join(directory, 'trace');
  const run = (extra = {}) => spawnSync('sh', [path.join(directory, 'rocketmq/init-topics.sh')], {
    env: {
      ...process.env,
      PATH: tools + ':' + process.env.PATH,
      JAVA_HOME: javaHome,
      ROCKETMQ_HOME: path.join(directory, 'home'),
      ROCKETMQ_NAMESRV_ADDR: 'nameserver:9876',
      JAVA_OPT_EXT: '-Xms1g -Xmx1g',
      TRACE: trace,
      ...extra,
    },
    encoding: 'utf8',
  });
  return { run, trace };
}

test('topic initialization invokes the admin CLI with bounded memory and canonical topic types', async (t) => {
  const f = await fixture(t);
  const result = f.run();
  assert.equal(result.status, 0, result.stderr);
  const calls = (await readFile(f.trace, 'utf8')).trim().split('\n').map(JSON.parse);
  const topics = (await readFile(new URL('topics.tsv', source), 'utf8')).trim().split('\n')
    .filter((line) => line && !line.startsWith('#')).map((line) => line.split(/\s+/));
  assert.equal(calls.length, topics.length);
  for (const [index, args] of calls.entries()) {
    assert.ok(args.includes('-Xmx96m'));
    assert.ok(args.includes('-XX:MaxMetaspaceSize=64m'));
    assert.ok(!args.includes('-Xmx1g'));
    assert.ok(args.includes('org.apache.rocketmq.tools.command.MQAdminStartup'));
    assert.equal(args[args.indexOf('-t') + 1], topics[index][0]);
    assert.equal(args[args.indexOf('-a') + 1], '+message.type=' + topics[index][1]);
  }
});

test('failed admin commands retain a redacted diagnostic after bounded retries', async (t) => {
  const f = await fixture(t);
  const result = f.run({ FAIL: '1' });
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /diagnostic-exception/);
  assert.match(result.stderr, /\[REDACTED\]/);
  assert.ok(!result.stderr.includes(secret));
  assert.equal((await readFile(f.trace, 'utf8')).trim().split('\n').length, 30);
});

test('a success-looking message with a failing exit status cannot finish initialization', async (t) => {
  const f = await fixture(t);
  const result = f.run({ SPURIOUS: '1' });
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /bounded retries/);
});
