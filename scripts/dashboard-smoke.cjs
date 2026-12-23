// Optional UI browser test. Requires npm install playwright and npx playwright install chromium.
// Run against a fresh evaluation-mode server (with the configured webhook secret and ADMIN_PASSWORD).
const { chromium } = require('playwright');
const assert = require('node:assert/strict');
(async () => {
 const browser = await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH||undefined,args:['--no-sandbox','--disable-dev-shm-usage']});
 const page=await browser.newPage({viewport:{width:1440,height:1050}});
 const errors=[];
 page.on('pageerror',e=>errors.push(e.message));
 page.on('console',m=>{if(m.type()==='error')console.log('browser console:',m.text())});
 const base=process.env.BASE_URL||'http://localhost:8080';
 const click=async (name)=>page.getByRole('button',{name,exact:true}).first().click();
 const waitText=async(text)=>page.getByText(text,{exact:false}).first().waitFor({timeout:15000});
 try{
  await page.goto(base+'/app');await page.locator('#demoBtn').waitFor();await click('Start demo');await waitText('Demo is active');
  await page.locator('select[name="restaurant"] option').first().waitFor({state:'attached'});
  await page.getByRole('button',{name:'Add +',exact:true}).first().click();
  await page.locator('#placeBtn:not([disabled])').waitFor();
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:process.env.SCREENSHOT_DIR+'/customer.png',fullPage:true});
  await click('Place order');await page.getByRole('button',{name:/Pay .*mock/}).first().click();await waitText('Signed mock payment received');
  await click('Restaurant');await click('Accept order');await click('Mark ready');
  await click('Rider');await click('Accept delivery');await click('Confirm pickup');
  await click('Customer');await click('My orders');
  await page.locator('#trackingArea .step.current').filter({hasText:'On the way'}).waitFor();
  await page.locator('#trackingArea .pin.rider').waitFor();
  await page.locator('#trackingArea .tracking-tag').filter({hasText:'Live'}).waitFor();
  const before=await page.locator('#trackingArea .pin.rider').getAttribute('style');
  const beforeGps=await page.locator('#trackingArea .inline-note').last().innerText();
  await page.waitForTimeout(6200);
  const after=await page.locator('#trackingArea .pin.rider').getAttribute('style');
  // Plot bounds can shift as the rider enters the pickup/dropoff rectangle.
  const loc=await page.locator('#trackingArea').innerText();assert.match(loc,/Latest GPS/);
  assert.notEqual(beforeGps,await page.locator('#trackingArea .inline-note').last().innerText());
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:process.env.SCREENSHOT_DIR+'/tracking.png',fullPage:true});
  await click('Order support');await click('Ask support');await page.locator('.support-answer').waitFor();
  await click('Rider');await click('Mark delivered');await click('Customer');await click('My orders');
  await page.locator('#trackingArea .tracking-eta').getByText('Delivered',{exact:true}).waitFor();
  if(process.env.ADMIN_PASSWORD){
   await click('Account');await page.locator('#loginForm [name=username]').fill('admin');await page.locator('#loginForm [name=password]').fill(process.env.ADMIN_PASSWORD);
   await page.locator('#loginForm button[type=submit]').click();await page.getByRole('heading',{name:'Operations',exact:true}).waitFor();
   await page.locator('td').first().waitFor();
   await page.locator('button[data-action=accounts]').click();await page.locator('#accountForm [name=username]').fill('smoke-user-'+Date.now());await page.locator('#accountForm [name=password]').fill('browser-smoke-only-123');await page.locator('#accountForm button[type=submit]').click();await waitText('Account created. ID:');
  }
  assert.deepEqual(errors,[]);
  console.log('Dashboard smoke passed: demo, checkout, signed payment, kitchen, offer, pickup, SSE, support, delivery, optional admin. GPS plot changed:',before!==after);
  await page.setViewportSize({width:390,height:844});await click('Customer');await page.waitForTimeout(400);
  if(process.env.SCREENSHOT_DIR)await page.screenshot({path:process.env.SCREENSHOT_DIR+'/mobile.png',fullPage:true});
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth),true);
 }catch(e){if(process.env.SCREENSHOT_DIR)await page.screenshot({path:process.env.SCREENSHOT_DIR+'/failure.png',fullPage:true});throw e}
 finally{await browser.close()}
})().catch(e=>{console.error(e);process.exit(1)});
