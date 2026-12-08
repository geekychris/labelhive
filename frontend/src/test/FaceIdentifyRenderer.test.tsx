import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { FaceIdentifyRenderer } from '../sdk/renderers/FaceIdentifyRenderer';
import { renderers } from '../sdk/renderers';

const config = { allowNewName: true, extraChoices: ['different_people', 'not_a_face'], maxImages: 12 };
const payload = {
  images: ['https://x.test/a.jpg', 'https://x.test/b.jpg'],
  contextImage: 'https://x.test/group.jpg',
  caption: 'Birthday 2019',
  candidates: [{ id: 'p1', name: 'Ada' }, { id: 7, name: 'Grace' }],
};

function setup(over: Partial<{ config: any; payload: any; value: any; readOnly: boolean; focused: boolean }> = {}) {
  const onChange = vi.fn();
  const onAnswered = vi.fn();
  const utils = render(
    <FaceIdentifyRenderer config={over.config ?? config} payload={over.payload ?? payload}
                          value={over.value} onChange={onChange} onAnswered={onAnswered}
                          readOnly={over.readOnly} focused={over.focused} />,
  );
  return { onChange, onAnswered, ...utils };
}

describe('FaceIdentifyRenderer', () => {
  it('is registered for FACE_IDENTIFY', () => {
    expect(renderers['FACE_IDENTIFY']).toBe(FaceIdentifyRenderer);
  });

  it('renders face images, the context image, caption and candidates', () => {
    setup();
    expect(screen.getByAltText('Face 1')).toHaveAttribute('src', 'https://x.test/a.jpg');
    expect(screen.getByAltText('Face 2')).toHaveAttribute('src', 'https://x.test/b.jpg');
    expect(screen.getByAltText('Context')).toHaveAttribute('src', 'https://x.test/group.jpg');
    expect(screen.getByText('Birthday 2019')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Ada/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Grace/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Different people' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Not a face' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Skip' })).toBeInTheDocument();
  });

  it('emits {candidateId} when a candidate is clicked and marks it selected', async () => {
    const { onChange, onAnswered } = setup();
    await userEvent.click(screen.getByRole('button', { name: /Grace/ }));
    expect(onChange).toHaveBeenCalledWith({ candidateId: 7 });
    expect(onAnswered).toHaveBeenCalled();
  });

  it('shows the current value as pressed', () => {
    setup({ value: { candidateId: 'p1' } });
    expect(screen.getByRole('button', { name: /Ada/ })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('button', { name: /Grace/ })).toHaveAttribute('aria-pressed', 'false');
  });

  it('keys 1-8 pick candidates; 9 and out-of-range do nothing', async () => {
    const { onChange } = setup();
    await userEvent.keyboard('2');
    expect(onChange).toHaveBeenLastCalledWith({ candidateId: 7 });
    onChange.mockClear();
    await userEvent.keyboard('3');
    await userEvent.keyboard('9');
    await userEvent.keyboard('0');
    expect(onChange).not.toHaveBeenCalled();
    await userEvent.keyboard('1');
    expect(onChange).toHaveBeenLastCalledWith({ candidateId: 'p1' });
  });

  it('supports eight candidates on keys 1-8', async () => {
    const many = Array.from({ length: 8 }, (_, i) => ({ id: `c${i}`, name: `Name ${i}` }));
    const { onChange } = setup({ payload: { ...payload, candidates: many } });
    await userEvent.keyboard('8');
    expect(onChange).toHaveBeenLastCalledWith({ candidateId: 'c7' });
  });

  it('typing a name emits the trimmed {newName}; clearing it emits undefined', async () => {
    const { onChange } = setup();
    const box = screen.getByPlaceholderText('Full name');
    await userEvent.type(box, '  Bob Ray ');
    expect(onChange).toHaveBeenLastCalledWith({ newName: 'Bob Ray' });
    await userEvent.clear(box);
    expect(onChange).toHaveBeenLastCalledWith(undefined);
  });

  it('digits typed in the name box do not trigger candidate shortcuts', async () => {
    const { onChange } = setup();
    await userEvent.type(screen.getByPlaceholderText('Full name'), '12');
    expect(onChange).not.toHaveBeenCalledWith({ candidateId: 'p1' });
    expect(onChange).toHaveBeenLastCalledWith({ newName: '12' });
  });

  it('hides the name box when allowNewName is false', () => {
    setup({ config: { ...config, allowNewName: false } });
    expect(screen.queryByPlaceholderText('Full name')).not.toBeInTheDocument();
  });

  it('extra choices emit {choice}; Skip emits {skip: true}', async () => {
    const { onChange } = setup();
    await userEvent.click(screen.getByRole('button', { name: 'Not a face' }));
    expect(onChange).toHaveBeenLastCalledWith({ choice: 'not_a_face' });
    await userEvent.click(screen.getByRole('button', { name: 'Different people' }));
    expect(onChange).toHaveBeenLastCalledWith({ choice: 'different_people' });
    await userEvent.click(screen.getByRole('button', { name: 'Skip' }));
    expect(onChange).toHaveBeenLastCalledWith({ skip: true });
  });

  it('uses the default extra choices when the config has none', () => {
    setup({ config: {} });
    expect(screen.getByRole('button', { name: 'Different people' })).toBeInTheDocument();
  });

  it('shows a clear message when an image fails to load', () => {
    setup();
    fireEvent.error(screen.getByAltText('Face 2'));
    expect(screen.getByRole('alert')).toHaveTextContent(/Couldn't load image 2/);
    expect(screen.getByAltText('Face 1')).toBeInTheDocument();
    fireEvent.error(screen.getByAltText('Context'));
    expect(screen.getAllByRole('alert')).toHaveLength(2);
  });

  it('readOnly shows the value but ignores clicks, typing and keys', async () => {
    const { onChange } = setup({ readOnly: true, value: { candidateId: 'p1' } });
    expect(screen.getByRole('button', { name: /Ada/ })).toHaveAttribute('aria-pressed', 'true');
    await userEvent.click(screen.getByRole('button', { name: /Grace/ }));
    await userEvent.keyboard('2');
    await userEvent.type(screen.getByPlaceholderText('Full name'), 'x');
    expect(onChange).not.toHaveBeenCalled();
  });

  it('does not react to keys when not focused', async () => {
    const { onChange } = setup({ focused: false });
    await userEvent.keyboard('1');
    expect(onChange).not.toHaveBeenCalled();
  });
});
