import { createRoot } from 'react-dom/client';
import { BrowserRouter, NavLink, Route, Routes } from 'react-router';
import { HistoryPage } from './HistoryPage';
import { SettingsPage } from './SettingsPage';
import { WaterPage } from './WaterPage';

createRoot(document.getElementById('root')).render(
  <BrowserRouter>
    <nav><NavLink to="/">Today</NavLink> <NavLink to="/history">History</NavLink> <NavLink to="/settings">Settings</NavLink></nav>
    <Routes>
      <Route path="/" element={<WaterPage />} />
      <Route path="/history" element={<HistoryPage />} />
      <Route path="/settings" element={<SettingsPage />} />
    </Routes>
  </BrowserRouter>,
);
