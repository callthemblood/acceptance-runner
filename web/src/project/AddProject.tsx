import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../api/client';
import { Field, Problem } from '../components/ui';

export function AddProject() {
  const [path, setPath] = useState('');
  const queries = useQueryClient();
  const add = useMutation({ mutationFn: api.addProject, onSuccess: () => { setPath(''); return queries.invalidateQueries({ queryKey: ['projects'] }); } });
  return (
    <form className="stack" style={{ maxWidth: 560 }} onSubmit={(e) => { e.preventDefault(); if (path.trim()) add.mutate(path.trim()); }}>
      <p>A project is one runner.yaml file. If the file does not exist yet, Runner creates it.</p>
      <Field label="Path to runner.yaml"><input className="mono" value={path} onChange={(e) => setPath(e.target.value)} placeholder="/Users/me/project/runner.yaml" /></Field>
      {add.error && <Problem error={add.error} />}
      <div><button disabled={add.isPending}>Add a project</button></div>
    </form>
  );
}
