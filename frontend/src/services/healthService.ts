import { apiRequest } from './apiClient';
import { invalidResponse, record } from './apiValidation';

export const healthService = {
  async check(): Promise<Record<string, string>> {
    const data = record(await apiRequest('/health', { auth: false }));
    return Object.values(data).every((value) => typeof value === 'string') ? data as Record<string, string> : invalidResponse();
  },
};
