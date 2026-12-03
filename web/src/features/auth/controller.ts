import { endpoints } from '../../shared/endpoints';
import type {
  AuthLoginRequest,
  AuthRegisterRequest,
  AuthEmailCodesRequest,
  AuthPasswordResetRequest,
} from '../../shared/protocol/http';
import {
  validateAuthChallengesData,
  validateAuthLoginData,
  validateAuthMeData,
  validateAuthRegisterData,
} from '../../shared/protocol/validators';
import { ApiClient, ApiError } from '../../shared/api';
import { SessionScope, StaleResponseError } from '../../shared/session';

export class AuthController {
  private revision = 0;
  private mutation = 0;
  constructor(
    readonly scope: SessionScope,
    readonly api: ApiClient,
    private readonly broadcast: () => void = () => {},
  ) {}
  async refresh(active = false) {
    if (this.mutation) return;
    const generation = this.scope.generation,
      revision = ++this.revision;
    try {
      const user = await this.api.request(endpoints.me, { active, validate: validateAuthMeData });
      if (revision === this.revision) this.scope.accept(generation, user);
    } catch (error) {
      if (error instanceof StaleResponseError || revision !== this.revision) return;
      this.scope.unavailable(generation);
      if (!(error instanceof ApiError && error.status === 401)) throw error;
    }
  }
  async login(request: AuthLoginRequest) {
    return this.authenticate(endpoints.auth.login, request, validateAuthLoginData);
  }
  async register(request: AuthRegisterRequest) {
    return this.authenticate(endpoints.auth.register, request, validateAuthRegisterData);
  }
  private async authenticate(
    path: string,
    body: AuthLoginRequest | AuthRegisterRequest,
    validate: typeof validateAuthLoginData,
  ) {
    const mutation = ++this.revision;
    this.mutation = mutation;
    const generation = this.scope.begin();
    try {
      const result = await this.api.request(path, { method: 'POST', body, public: true, validate });
      if (this.scope.accept(generation, result.user)) this.broadcast();
    } catch (error) {
      if (this.scope.current(generation)) this.scope.invalidate(generation);
      // A lost success response may still have changed the shared cookie.
      if (!(error instanceof StaleResponseError)) this.broadcast();
      throw error;
    } finally {
      if (this.mutation === mutation) this.mutation = 0;
    }
  }
  async logout() {
    const generation = this.scope.generation;
    await this.api.request(endpoints.auth.logout, { method: 'POST', body: {} });
    this.scope.invalidate(generation);
    this.broadcast();
  }
  /** Returns null when the deployment has disabled human verification. */
  challenge() {
    return this.api.request(endpoints.auth.challenges, {
      method: 'POST',
      body: { action: 'emailCode' },
      public: true,
      validate: validateAuthChallengesData,
    });
  }
  emailCode(request: AuthEmailCodesRequest) {
    return this.api.request<null>(endpoints.auth.emailCodes, {
      method: 'POST',
      body: request,
      public: true,
    });
  }
  resetPassword(request: AuthPasswordResetRequest) {
    return this.api.request<null>(endpoints.auth.passwordReset, {
      method: 'POST',
      body: request,
      public: true,
    });
  }
  async changedElsewhere() {
    this.mutation = 0;
    ++this.revision;
    this.scope.begin();
    await this.refresh();
  }
}
