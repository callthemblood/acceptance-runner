import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { App } from '../App';

export function openApp(path = '/') {
  render(<MemoryRouter initialEntries={[path]}><App /></MemoryRouter>);
  return userEvent.setup();
}

/** Picks an option of a list that may still be loading. */
export async function pick(user: ReturnType<typeof userEvent.setup>, label: string, option: string) {
  const list = await screen.findByLabelText(label);
  await user.selectOptions(list, await within(list).findByRole('option', { name: option }));
}
