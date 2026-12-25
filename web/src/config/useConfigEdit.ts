import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api, ApiError } from '../api/client';
import { useProject } from '../project/ProjectContext';

/**
 * One small change of runner.yaml that is saved at once, such as a mark on a test.
 * It is made on the file as it is now, so it never drops what someone changed meanwhile.
 */
export function useConfigEdit() {
  const { project } = useProject();
  const queries = useQueryClient();
  return useMutation({
    mutationFn: async (change: (text: string) => string) => {
      for (let attempt = 1; ; attempt++) {
        const file = await api.config(project.id);
        try { return await api.saveConfig(project.id, change(file.text), file.hash); } catch (e) {
          if (!(e instanceof ApiError && e.code === 'config_changed') || attempt === 3) throw e;
        }
      }
    },
    onSuccess: async (file) => {
      queries.setQueryData(['config', project.id], file);
      await Promise.all(['coverage', 'presets', 'tests'].map((key) => queries.invalidateQueries({ queryKey: [key, project.id] })));
    },
  });
}
