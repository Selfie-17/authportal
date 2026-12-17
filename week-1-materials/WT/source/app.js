function validateStudentInput(studentId, fullName, email) {
  if (!/^[A-Za-z]\d{6}$/.test(studentId.trim())) {
    return { valid: false, message: "Enter a valid ID such as N230001." };
  }
  if (fullName.trim().length < 2) {
    return { valid: false, message: "Enter your full name." };
  }
  if (!email.trim().toLowerCase().endsWith("@rguktn.ac.in")) {
    return { valid: false, message: "Use your @rguktn.ac.in email address." };
  }
  return { valid: true, message: `Verified ${fullName.trim()} (${studentId.trim().toUpperCase()})` };
}

if (typeof document !== "undefined") {
  const form = document.getElementById("studentForm");
  const output = document.getElementById("output");
  form?.addEventListener("submit", (e) => {
    e.preventDefault();
    const res = validateStudentInput(
      document.getElementById("studentId").value,
      document.getElementById("fullName").value,
      document.getElementById("email").value
    );
    output.textContent = res.message;
    output.style.color = res.valid ? "#166534" : "#991b1b";
  });
}
