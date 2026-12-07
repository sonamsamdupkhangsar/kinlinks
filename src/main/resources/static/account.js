(async () => {
  const response = await fetch('/api/session');
  if (response.status === 401) { location.assign('/login.html'); return; }
  if (!response.ok) { document.getElementById('account-status').textContent = 'Unable to read your login session.'; return; }
  const account = await response.json();
  document.getElementById('account-status').textContent = account.workspaceAllowed ? 'You are signed in. Records you create are private until you share them.' : 'This account cannot access this workspace.';
  document.getElementById('account-subject').textContent = 'Subject: ' + account.subject;
  document.getElementById('account-issuer').textContent = 'Issuer: ' + account.issuer;
  document.getElementById('continue-workspace').hidden = !account.workspaceAllowed;
  document.getElementById('owner-help').hidden = account.workspaceAllowed;
})().catch(() => { document.getElementById('account-status').textContent = 'Unable to connect to the application.'; });
document.getElementById('account-logout').onclick = async () => {
  const response = await fetch('/api/csrf');
  if (!response.ok) { location.assign('/login.html'); return; }
  const csrf = await response.json();
  const result = await fetch('/logout', {method:'POST', headers:{'Content-Type':'application/json',[csrf.header]:csrf.token},body:'{}'});
  if (result.ok || result.status === 401) location.assign('/login.html');
  else document.getElementById('account-status').textContent = 'Sign-out failed. Try again.';
};
