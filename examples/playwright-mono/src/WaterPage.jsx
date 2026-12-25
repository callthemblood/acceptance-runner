import { useState } from 'react';

const GOAL = 3;

export function WaterPage() {
  const [glasses, setGlasses] = useState(0);
  const [failed, setFailed] = useState(false);
  const add = async () => {
    const answer = await fetch('/api/glasses', { method: 'POST' });
    if (answer.ok) setGlasses((n) => n + 1);
    setFailed(!answer.ok);
  };
  return (
    <main>
      <h1>Water today</h1>
      <p role="status" data-testid="water-status">{failed ? 'Could not save' : glasses >= GOAL ? 'Goal reached' : `${GOAL - glasses} to go`}</p>
      <button type="button" data-testid="water-add" onClick={add}>Add a glass</button>
      <button type="button" data-testid="water-reset" onClick={() => setGlasses(0)}>Start again</button>
    </main>
  );
}
