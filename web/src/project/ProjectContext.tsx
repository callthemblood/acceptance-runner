import { useQuery } from '@tanstack/react-query';
import { createContext, useContext, useMemo, useState, type ReactNode } from 'react';
import { api } from '../api/client';
import type { Project } from '../api/types';
import { Problem } from '../components/ui';
import { readConfig } from '../config/readConfig';
import { NewProject } from '../pages/Setup/NewProject';

interface Current { projects: Project[]; project: Project; choose: (id: number) => void }
const Context = createContext<Current | null>(null);
const KEY = 'runner.project';
const remembered = () => { try { return Number(localStorage.getItem(KEY)); } catch { return 0; } };

export function ProjectProvider({ children }: { children: ReactNode }) {
  const { data: projects, error } = useQuery({ queryKey: ['projects'], queryFn: api.projects });
  const [id, setId] = useState(remembered);
  const value = useMemo(() => {
    const project = projects?.find((p) => p.id === id) ?? projects?.[0];
    return projects && project && {
      projects, project,
      choose: (next: number) => { setId(next); try { localStorage.setItem(KEY, String(next)); } catch { /* only a convenience */ } },
    };
  }, [projects, id]);
  if (error) return <main><Problem error={error} /></main>;
  if (!projects) return <main><p className="quiet">Loading…</p></main>;
  if (!value) return <main><NewProject choose={(next) => { setId(next); try { localStorage.setItem(KEY, String(next)); } catch { /* only a convenience */ } }} /></main>;
  return <Context value={value}>{children}</Context>;
}

export function useProject(): Current {
  const current = useContext(Context);
  if (!current) throw new Error('useProject needs a ProjectProvider');
  return current;
}

/** The project's runner.yaml as text and, when it has no mistakes, as data. */
export function useConfig() {
  const { project } = useProject();
  const query = useQuery({ queryKey: ['config', project.id], queryFn: () => api.config(project.id) });
  const config = useMemo(() => (query.data && query.data.errors.length === 0 ? readConfig(query.data.text) : null), [query.data]);
  return { project, file: query.data, config, error: query.error };
}
