import { test, expect } from '@playwright/test';
test('@extended 1000 long code messages remain virtualized while scrolling', async ({ page }) => {
  await page.goto('http://127.0.0.1:5173/chat/e2e/performance.html');
  await expect(page.locator('.timeline')).toBeVisible();
  await expect(page.locator('.message').first()).toBeVisible();
  const result = await page.evaluate(async () => {
    const area = document.querySelector('.timeline')!;
    const frames: number[] = [];
    let last = performance.now();
    let nodes = 0;
    for (let i = 0; i < 120; i++) {
      await new Promise<void>((resolve) =>
        requestAnimationFrame((now) => {
          frames.push(now - last);
          last = now;
          area.scrollTop = Math.min(area.scrollHeight - area.clientHeight, i * 120);
          nodes = Math.max(nodes, document.querySelectorAll('.message').length);
          resolve();
        }),
      );
    }
    const sorted = frames.slice(5).sort((a, b) => a - b);
    return {
      frames: frames.length,
      p95FrameMs: sorted[Math.floor(sorted.length * 0.95)],
      maxMountedMessages: nodes,
      estimatedFps: 1000 / (sorted.reduce((a, b) => a + b, 0) / sorted.length),
    };
  });
  expect(result.maxMountedMessages).toBeLessThan(50);
  expect(result.p95FrameMs).toBeLessThan(65);
  await test.info().attach('timeline-performance', {
    body: JSON.stringify(result),
    contentType: 'application/json',
  });
  await page.screenshot({ path: test.info().outputPath('timeline-performance.png') });
});
