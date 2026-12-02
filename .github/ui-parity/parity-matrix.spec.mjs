import { test, expect } from './evidence.mjs';
import { boot, navigate } from './interactions.mjs';
import { deviceSignature, expectedState } from './final-state.mjs';
import { scenes, themes, visualScenarios, visualSizes } from './visual-matrix.mjs';
import { capturePair, openReference } from './parity-evidence.mjs';

for (const size of visualSizes) for (const theme of themes) for (const scenario of visualScenarios) {
  for (const [scene, label] of Object.entries(scenes)) test(`${size.name} ${theme} ${scenario} ${scene}`, async ({ page, context }, info) => {
    await boot(page, size, scenario, theme);
    await navigate(page, label);
    const name = `${size.name}-${theme}-${scenario}-${scene}`;
    const reference = await openReference(context, size, scenario, theme, scene);
    try {
      const referenceState = JSON.parse(await reference.locator('body').getAttribute('data-reference-state'));
      expect(referenceState).toMatchObject({ scenario, platform: size.platform, scene, available_route_count: 0 });
      expect(deviceSignature(referenceState.devices)).toEqual(deviceSignature(expectedState(scenario).devices));
      await capturePair(page, reference, info, name, scene);
    } finally {
      await reference.close();
    }
  });
}
