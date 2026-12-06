// Rasterizes SVGs with headless Chromium. Usage: node render.js jobs.json
// jobs.json: [{"svg": "/abs/in.svg", "png": "/abs/out.png", "w": 512, "h": 512}, ...]
const { chromium } = require('playwright');
const fs = require('fs');
(async () => {
  const jobs = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
  const browser = await chromium.launch();
  const page = await browser.newPage();
  for (const j of jobs) {
    await page.setViewportSize({ width: j.w, height: j.h });
    const svg = fs.readFileSync(j.svg, 'utf8')
      .replace('<svg ', `<svg width="${j.w}" height="${j.h}" `);
    await page.setContent(
      `<html style="background:transparent"><body style="margin:0;background:transparent">${svg}</body></html>`);
    await page.screenshot({ path: j.png, omitBackground: true,
      clip: { x: 0, y: 0, width: j.w, height: j.h } });
  }
  await browser.close();
})();
