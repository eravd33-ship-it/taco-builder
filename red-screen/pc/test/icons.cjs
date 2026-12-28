// Draws the icons: the same picture as the phone app, a play button that is stopped. Run once: node test/icons.cjs
const { chromium } = require('playwright');
const path = require('path');
const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="24 24 60 60" width="100%" height="100%">
  <rect x="24" y="24" width="60" height="60" rx="13" fill="#b3121d"/><path d="M44 38V70L72 54Z" fill="#fff"/>
  <path d="M34 74 74 34" stroke="#b3121d" stroke-width="11"/><path d="M34 74 74 34" stroke="#57d163" stroke-width="5.5" stroke-linecap="round"/></svg>`;
(async () => {
  const browser = await chromium.launch();
  const page = await browser.newPage();
  for (const size of [16, 32, 48, 128]) {
    await page.setViewportSize({ width: size, height: size });
    await page.setContent(`<style>*{margin:0;display:block}</style>${svg}`);
    await page.screenshot({ path: path.join(__dirname, `../extension/icon${size}.png`), omitBackground: true });
  }
  await browser.close();
})();
