import { Link } from 'react-router';
import type { ConfigError } from '../api/types';

export const ConfigErrors = ({ errors }: { errors: ConfigError[] }) => (
  <div role="alert" className="stack">
    <h2>runner.yaml needs a fix</h2>
    <ul>{errors.map((e) => <li key={`${e.field}${e.line}`} className="error">{e.line === null ? '' : `Line ${e.line}: `}{e.message}</li>)}</ul>
    <p><Link to="/configuration">Open Configuration</Link></p>
  </div>
);
