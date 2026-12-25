const DAYS = [['Monday', 3], ['Tuesday', 2]];

export function HistoryPage() {
  return (
    <main>
      <h1>History</h1>
      <ul>{DAYS.map(([day, glasses]) => <li key={day} data-testid={`day-${day}`}>{day}: {glasses}</li>)}</ul>
    </main>
  );
}
