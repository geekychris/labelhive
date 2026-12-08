import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { JobBuilder } from '../pages/admin/JobBuilder';
import { JobSettingsPanel } from '../components/JobSettingsPanel';
import { parseGoldCadence } from '../api/goldCadence';
import type { Job } from '../api/types';

const fetchMock = vi.fn();
const jsonResp = (body: any) => new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
const schema = { type: 'MULTIPLE_CHOICE', variantSchema: { fields: [] } };

function route() {
  fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
    if (url === '/api/templates') return jsonResp([{ type: 'MULTIPLE_CHOICE' }]);
    if (url.startsWith('/api/templates/')) return jsonResp(schema);
    if (init?.method === 'PUT' || init?.method === 'PATCH' || init?.method === 'POST') return jsonResp({ id: 1 });
    return new Response('unexpected', { status: 500 });
  });
}

describe('gold cadence input', () => {
  beforeEach(() => vi.stubGlobal('fetch', fetchMock));
  afterEach(() => { fetchMock.mockReset(); vi.unstubAllGlobals(); });

  it('parses: empty = default 3, an explicit 0 stays 0', () => {
    expect(parseGoldCadence('')).toBe(3);
    expect(parseGoldCadence('  ')).toBe(3);
    expect(parseGoldCadence('0')).toBe(0);
    expect(parseGoldCadence('5')).toBe(5);
    expect(parseGoldCadence('-2')).toBe(3);
    expect(parseGoldCadence('abc')).toBe(3);
  });

  it('JobBuilder: a cleared cadence box means the default 3 (not a light job); typing 0 means light', async () => {
    route();
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(<QueryClientProvider client={qc}><MemoryRouter initialEntries={['/jobs/new']}>
      <Routes><Route path="/jobs/new" element={<JobBuilder />} /></Routes></MemoryRouter></QueryClientProvider>);
    await userEvent.click(screen.getByRole('button', { name: '4. Quality settings' }));
    const box = screen.getByLabelText(/Gold cadence/) as HTMLInputElement;
    await userEvent.clear(box);
    expect(box.value).toBe('');
    await userEvent.click(screen.getByRole('button', { name: '7. Review' }));
    expect(screen.getByText(/cadence 3\)/)).toBeInTheDocument();
    expect(screen.queryByText(/cadence 0\)/)).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: '4. Quality settings' }));
    await userEvent.type(screen.getByLabelText(/Gold cadence/), '0');
    await userEvent.click(screen.getByRole('button', { name: '7. Review' }));
    expect(screen.getByText(/cadence 0\)/)).toBeInTheDocument();
  });

  it('JobSettingsPanel: clearing the box saves 3, typing 0 saves 0', async () => {
    route();
    const job = { id: 1, name: 'j', templateType: 'MULTIPLE_CHOICE', templateConfig: {}, goldCadence: 5, tasksPerPage: 1,
      minJudgments: 1, maxJudgments: 1, trustFloor: 0.7, promoteAgreementMin: 0.9, autoPromoteToGold: false,
      endOfWorkMessage: 'COME_BACK_LATER' } as unknown as Job;
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(<QueryClientProvider client={qc}><JobSettingsPanel job={job} /></QueryClientProvider>);
    const box = (await screen.findAllByRole('spinbutton'))[0] as HTMLInputElement;
    expect(box.value).toBe('5');
    await userEvent.clear(box);
    await userEvent.click(screen.getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(fetchMock.mock.calls.some(c => c[1]?.method && c[1].method !== 'GET')).toBe(true));
    const sent = (i: number) => JSON.parse(fetchMock.mock.calls.filter(c => c[1]?.method && c[1].method !== 'GET')[i][1].body);
    expect(sent(0).goldCadence).toBe(3);

    await userEvent.type(box, '0');
    await userEvent.click(screen.getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(fetchMock.mock.calls.filter(c => c[1]?.method && c[1].method !== 'GET').length).toBe(2));
    expect(sent(1).goldCadence).toBe(0);
  });
});
