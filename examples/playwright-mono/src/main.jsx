import { useState } from 'react';
import { createRoot } from 'react-dom/client';

const GOAL = 3;

function Tracker() {
  const [glasses, setGlasses] = useState(0);
  return (
    <main>
      <h1>Water today</h1>
      <p role="status">{glasses >= GOAL ? 'Goal reached' : `${GOAL - glasses} to go`}</p>
      <button type="button" onClick={() => setGlasses(glasses + 1)}>Add a glass</button>
    </main>
  );
}

createRoot(document.getElementById('root')).render(<Tracker />);
