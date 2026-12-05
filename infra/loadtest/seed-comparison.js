import { setup as createFixture } from './smoke.js';
export const options = { vus: 1, iterations: 1, setupTimeout: '5m', thresholds: { checks: ['rate==1'] } };
export function setup() {
  const fixtures = [];
  for (let i=0;i<10;i++) fixtures.push(createFixture());
  console.log('FIXTURE_JSON=' + JSON.stringify(fixtures));
}
export default function() {}

