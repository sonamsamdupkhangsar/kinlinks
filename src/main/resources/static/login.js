const errorCode = new URLSearchParams(location.search).get('error');
const errorElement = document.getElementById('login-error');
errorElement.hidden = errorCode === null;
if (errorCode && /^[a-zA-Z0-9_]{1,80}$/.test(errorCode)) {
  errorElement.textContent += ' Error code: ' + errorCode + '. Share this code and the nearby OpenIssuer login failure lines from the server terminal; do not share the secret.';
}
