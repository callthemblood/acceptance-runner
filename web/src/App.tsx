import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { NavLink, Route, Routes, useLocation, useNavigate } from 'react-router';
import { ApiError } from './api/client';
import { Configuration } from './pages/Configuration/Configuration';
import { Coverage } from './pages/Coverage/Coverage';
import { CurrentRun } from './pages/CurrentRun/CurrentRun';
import { RunPage } from './pages/CurrentRun/RunPage';
import { Folders } from './pages/Folders/Folders';
import { History } from './pages/History/History';
import { Guide } from './pages/Guide/Guide';
import { NewRun } from './pages/NewRun/NewRun';
import { CheckSetup } from './pages/Setup/CheckSetup';
import { NewProject } from './pages/Setup/NewProject';
import { Tests } from './pages/Tests/Tests';
import { ProjectProvider, useProject } from './project/ProjectContext';

const TABS = [['/', 'New run'], ['/current', 'Current run'], ['/history', 'History'], ['/tests', 'Tests'], ['/coverage', 'Coverage'], ['/configuration', 'Configuration']] as const;

function Header() {
  const { projects, project, choose } = useProject();
  const { pathname } = useLocation();
  const navigate = useNavigate();
  // A run belongs to its project, so its page is left before another project is chosen.
  const [next, setNext] = useState<number | null>(null);
  const onRun = pathname.startsWith('/runs/');
  const change = (id: number) => { if (onRun) navigate('/history'); setNext(id); };
  useEffect(() => { if (next !== null && !onRun) { choose(next); setNext(null); } }, [next, onRun]);
  return (
    <header className="top">
      <strong className="brand">Runner</strong>
      <nav aria-label="Sections">{TABS.map(([to, name]) => <NavLink key={to} to={to} end={to === '/'}>{name}</NavLink>)}</nav>
      <NavLink className="help" to="/guide">Guide</NavLink>
      <label className="row"><span className="quiet">Project</span>
        <select style={{ width: 'auto' }} value={project.id} onChange={(e) => (e.target.value === 'new' ? void navigate('/new-project') : change(Number(e.target.value)))}>
          {projects.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
          <option value="new">New project…</option>
        </select>
      </label>
    </header>
  );
}

/** Pages keep their own form state, so another project starts them afresh. */
function Pages() {
  const { project, choose } = useProject();
  return (
    <main key={project.id}>
      <Routes>
        <Route path="/" element={<NewRun />} />
        <Route path="/current" element={<CurrentRun />} />
        <Route path="/runs/:id" element={<RunPage />} />
        <Route path="/history" element={<History />} />
        <Route path="/tests" element={<Tests />} />
        <Route path="/coverage" element={<Coverage />} />
        <Route path="/configuration" element={<Configuration />} />
        <Route path="/configuration/check" element={<CheckSetup />} />
        <Route path="/new-project" element={<NewProject choose={choose} />} />
        <Route path="/guide" element={<Guide />} />
        <Route path="/configuration/folders/:repo" element={<Folders />} />
        <Route path="*" element={<h1>Page not found</h1>} />
      </Routes>
    </main>
  );
}

export function App() {
  const [queries] = useState(() => new QueryClient({
    defaultOptions: { queries: { retry: (count, error) => error instanceof ApiError && error.status === 0 && count < 1, retryDelay: 200 } },
  }));
  return <QueryClientProvider client={queries}><ProjectProvider><Header /><Pages /></ProjectProvider></QueryClientProvider>;
}
